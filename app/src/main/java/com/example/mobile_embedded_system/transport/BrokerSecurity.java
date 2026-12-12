package com.example.mobile_embedded_system.transport;

import org.eclipse.paho.client.mqttv3.MqttConnectOptions;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.CertificateParsingException;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import javax.security.auth.x500.X500Principal;

/**
 * Учётные данные и доверенный сертификат для брокера, который не входит в системное хранилище
 * (тестовый стенд: самоподписанный CA и логин/пароль). Без экземпляра этого класса
 * {@link MqttTransportManager} доверяет системным CA.
 *
 * <p>Здесь же живёт то, что не зависит от экземпляра: проверка адреса брокера (только {@code ssl://}) и
 * проверка имени хоста по сертификату (SAN, при отсутствии SAN-имён - CN).
 */
public final class BrokerSecurity {

    private static final int SAN_DNS = 2;
    private static final int SAN_IP = 7;
    private static final Pattern IPV4 = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");

    private final String username;
    private final char[] password;
    private final SSLSocketFactory socketFactory;

    private BrokerSecurity(String username, char[] password, SSLSocketFactory socketFactory) {
        this.username = username;
        this.password = password;
        this.socketFactory = socketFactory;
    }

    /**
     * @param username    логин или null, если брокер без авторизации
     * @param password    пароль, используется вместе с логином
     * @param trustedCaPem PEM-сертификат, которому доверяем вместо системных CA, или null
     */
    public static BrokerSecurity of(String username, String password, byte[] trustedCaPem)
            throws GeneralSecurityException, IOException {
        SSLSocketFactory factory = null;
        if (trustedCaPem != null) {
            Certificate ca = CertificateFactory.getInstance("X.509")
                    .generateCertificate(new ByteArrayInputStream(trustedCaPem));
            KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
            store.load(null, null);
            store.setCertificateEntry("stand-ca", ca);
            TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            trust.init(store);
            SSLContext context = SSLContext.getInstance("TLSv1.2");
            context.init(null, trust.getTrustManagers(), null);
            factory = context.getSocketFactory();
        }
        return new BrokerSecurity(username, password != null ? password.toCharArray() : null, factory);
    }

    /**
     * Накладывается после настроек по умолчанию: логин/пароль и, если задан CA, свой TLS-контекст.
     * Проверка имени хоста включается всегда, чужой CA её не отменяет.
     */
    void applyTo(MqttConnectOptions options) {
        options.setHttpsHostnameVerificationEnabled(true);
        if (username != null) {
            options.setUserName(username);
            if (password != null) {
                options.setPassword(password);
            }
        }
        if (socketFactory != null) {
            options.setSocketFactory(socketFactory);
        }
    }

    /**
     * Проверка адреса брокера: допустим только {@code ssl://хост[:порт]}. {@code tcp://}, {@code ws://} и любая
     * другая схема, а также адрес без хоста отклоняются: открытый MQTT в приложении не используется.
     *
     * @return null, если адрес годен; иначе текст ошибки (без самого адреса, чтобы не светить его в логах)
     */
    public static String brokerUrlError(String url) {
        if (url == null || url.trim().isEmpty()) {
            return "Адрес брокера не задан";
        }
        if (!url.startsWith("ssl://")) {
            int separator = url.indexOf("://");
            String scheme = separator > 0 ? url.substring(0, separator) : "(нет схемы)";
            return "Разрешён только ssl://, схема '" + scheme + "' отклонена";
        }
        try {
            URI uri = new URI(url);
            if (uri.getHost() == null || uri.getHost().isEmpty()) {
                return "В адресе брокера нет имени хоста";
            }
        } catch (URISyntaxException e) {
            return "Адрес брокера не разобран: " + e.getReason();
        }
        return null;
    }

    /**
     * Проверка имени хоста сертификатом брокера по правилам RFC 6125: если у сертификата есть SAN-имена
     * (DNS или IP), сравнение идёт только с ними и CN игнорируется; CN берётся лишь когда SAN-имён нет и
     * хост - не IP-адрес. Подстановка {@code *.} закрывает ровно одну левую метку.
     *
     * @param host              имя или IP-адрес, к которому подключаемся
     * @param subjectAlternativeNames записи SAN в виде {@code [тип (Integer), значение (String)]},
     *                                как у {@link X509Certificate#getSubjectAlternativeNames()}; может быть null
     * @param subjectCn         CN субъекта или null
     */
    public static boolean hostMatchesCertificate(String host,
                                                 Collection<? extends List<?>> subjectAlternativeNames,
                                                 String subjectCn) {
        String wanted = normalizeHost(host);
        if (wanted.isEmpty()) {
            return false;
        }
        boolean wantedIsIp = isIpLiteral(wanted);
        boolean anySanName = false;
        if (subjectAlternativeNames != null) {
            for (List<?> entry : subjectAlternativeNames) {
                if (entry == null || entry.size() < 2
                        || !(entry.get(0) instanceof Integer) || !(entry.get(1) instanceof String)) {
                    continue;
                }
                int type = (Integer) entry.get(0);
                String value = (String) entry.get(1);
                if (type == SAN_DNS) {
                    anySanName = true;
                    if (!wantedIsIp && dnsMatches(wanted, value)) {
                        return true;
                    }
                } else if (type == SAN_IP) {
                    anySanName = true;
                    if (wantedIsIp && ipEquals(wanted, normalizeHost(value))) {
                        return true;
                    }
                }
            }
        }
        if (anySanName) {
            return false;
        }
        return !wantedIsIp && subjectCn != null && dnsMatches(wanted, subjectCn);
    }

    public static boolean hostMatchesCertificate(String host, X509Certificate certificate) {
        if (certificate == null) {
            return false;
        }
        Collection<List<?>> names;
        try {
            names = certificate.getSubjectAlternativeNames();
        } catch (CertificateParsingException e) {
            return false;
        }
        String cn = commonName(certificate.getSubjectX500Principal().getName(X500Principal.RFC2253));
        return hostMatchesCertificate(host, names, cn);
    }

    /**
     * Верификатор имени хоста поверх рукопожатия: сертификат сервера из сессии сверяется с именем,
     * к которому подключались. Любая ошибка - отказ.
     */
    static HostnameVerifier strictHostnameVerifier() {
        return (host, session) -> {
            try {
                Certificate[] chain = session.getPeerCertificates();
                return chain != null && chain.length > 0 && chain[0] instanceof X509Certificate
                        && hostMatchesCertificate(host, (X509Certificate) chain[0]);
            } catch (SSLPeerUnverifiedException | RuntimeException e) {
                return false;
            }
        };
    }

    /** Первый CN из DN в формате RFC 2253 (самый специфичный) или null. */
    static String commonName(String distinguishedName) {
        if (distinguishedName == null) {
            return null;
        }
        StringBuilder current = new StringBuilder();
        int length = distinguishedName.length();
        for (int i = 0; i <= length; i++) {
            char c = i < length ? distinguishedName.charAt(i) : ',';
            if (c == '\\' && i + 1 < length) {
                char next = distinguishedName.charAt(i + 1);
                if (i + 2 < length && isHex(next) && isHex(distinguishedName.charAt(i + 2))) {
                    current.append((char) Integer.parseInt(distinguishedName.substring(i + 1, i + 3), 16));
                    i += 2;
                } else {
                    current.append(next);
                    i += 1;
                }
            } else if (c == ',' || c == '+') {
                String rdn = current.toString().trim();
                if (rdn.regionMatches(true, 0, "CN=", 0, 3)) {
                    return rdn.substring(3);
                }
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        return null;
    }

    private static boolean isHex(char c) {
        return Character.digit(c, 16) >= 0;
    }

    private static String normalizeHost(String host) {
        if (host == null) {
            return "";
        }
        String h = host.trim().toLowerCase(Locale.ROOT);
        if (h.startsWith("[") && h.endsWith("]")) {
            h = h.substring(1, h.length() - 1);
        }
        while (h.endsWith(".")) {
            h = h.substring(0, h.length() - 1);
        }
        return h;
    }

    private static boolean isIpLiteral(String host) {
        return host.indexOf(':') >= 0 || IPV4.matcher(host).matches();
    }

    private static boolean ipEquals(String wanted, String candidate) {
        if (wanted.equals(candidate)) {
            return true;
        }
        if (wanted.indexOf(':') < 0 || candidate.indexOf(':') < 0) {
            return false;
        }
        try {
            // оба - литералы IPv6, DNS не задействуется
            return Arrays.equals(InetAddress.getByName(wanted).getAddress(), InetAddress.getByName(candidate).getAddress());
        } catch (IOException e) {
            return false;
        }
    }

    private static boolean dnsMatches(String host, String pattern) {
        String p = normalizeHost(pattern);
        if (p.isEmpty()) {
            return false;
        }
        if (p.startsWith("*.")) {
            String suffix = p.substring(2);
            int firstDot = host.indexOf('.');
            return suffix.indexOf('.') > 0 && firstDot > 0 && host.substring(firstDot + 1).equals(suffix);
        }
        return host.equals(p);
    }
}
