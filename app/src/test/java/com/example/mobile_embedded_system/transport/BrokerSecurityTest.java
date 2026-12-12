package com.example.mobile_embedded_system.transport;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * Проверка адреса брокера (только ssl://) и имени хоста по сертификату (SAN, CN).
 */
public class BrokerSecurityTest {

    private static List<?> dns(String name) {
        return Arrays.asList(2, name);
    }

    private static List<?> ip(String address) {
        return Arrays.asList(7, address);
    }

    private static Collection<List<?>> sans(List<?>... entries) {
        return Arrays.asList(entries);
    }

    /** SAN сертификата сервера тестового стенда (emulator/stand/lib.sh). */
    private static Collection<List<?>> standSans() {
        return sans(dns("broker"), dns("localhost"), ip("127.0.0.1"), ip("::1"), ip("10.0.2.2"));
    }

    // ---- адрес брокера -----------------------------------------------------------------------

    @Test
    public void tcpAndOtherPlainSchemesAreRefusedWithAClearMessage() {
        String error = BrokerSecurity.brokerUrlError("tcp://broker.hivemq.com:1883");

        assertNotNull(error);
        assertTrue("в сообщении должно быть, что разрешено: " + error, error.contains("ssl://"));
        assertTrue("и какая схема отклонена: " + error, error.contains("tcp"));
        assertNotNull(BrokerSecurity.brokerUrlError("ws://broker:80"));
        assertNotNull(BrokerSecurity.brokerUrlError("mqtt://broker:1883"));
        assertNotNull(BrokerSecurity.brokerUrlError("broker:8883"));
        assertNotNull(BrokerSecurity.brokerUrlError("SSL://broker:8883"));
    }

    @Test
    public void emptyOrHostlessAddressIsRefused() {
        assertNotNull(BrokerSecurity.brokerUrlError(null));
        assertNotNull(BrokerSecurity.brokerUrlError("  "));
        assertNotNull(BrokerSecurity.brokerUrlError("ssl://"));
        assertNotNull(BrokerSecurity.brokerUrlError("ssl://:8883"));
    }

    @Test
    public void sslAddressesAreAccepted() {
        assertNull(BrokerSecurity.brokerUrlError("ssl://10.0.2.2:8883"));
        assertNull(BrokerSecurity.brokerUrlError("ssl://broker.example.org:8883"));
        assertNull(BrokerSecurity.brokerUrlError("ssl://broker"));
    }

    @Test
    public void refusalMessageDoesNotEchoCredentialsFromTheAddress() {
        String error = BrokerSecurity.brokerUrlError("tcp://user:topsecret@broker:1883");

        assertNotNull(error);
        assertFalse(error.contains("topsecret"));
        assertFalse(error.contains("user"));
    }

    // ---- имя хоста и сертификат --------------------------------------------------------------

    @Test
    public void hostnameNotInTheSanIsRefusedAndNamesInItAreAccepted() {
        assertTrue(BrokerSecurity.hostMatchesCertificate("broker", standSans(), "mes-stand-test-ca"));
        assertTrue(BrokerSecurity.hostMatchesCertificate("LocalHost", standSans(), null));
        assertTrue(BrokerSecurity.hostMatchesCertificate("10.0.2.2", standSans(), null));
        assertTrue(BrokerSecurity.hostMatchesCertificate("::1", standSans(), null));
        assertTrue("та же запись IPv6 в другой форме", BrokerSecurity.hostMatchesCertificate("0:0:0:0:0:0:0:1", standSans(), null));
        assertTrue("IPv6 в скобках", BrokerSecurity.hostMatchesCertificate("[::1]", standSans(), null));

        assertFalse(BrokerSecurity.hostMatchesCertificate("attacker.example.org", standSans(), null));
        assertFalse(BrokerSecurity.hostMatchesCertificate("10.0.2.3", standSans(), null));
    }

    @Test
    public void wrongCommonNameIsRefusedWhenThereAreNoSanNames() {
        assertTrue(BrokerSecurity.hostMatchesCertificate("broker", null, "broker"));
        assertTrue(BrokerSecurity.hostMatchesCertificate("broker", Collections.emptyList(), "Broker"));
        assertFalse("CN другого хоста", BrokerSecurity.hostMatchesCertificate("attacker.example.org", null, "broker"));
        assertFalse("нет ни SAN, ни CN", BrokerSecurity.hostMatchesCertificate("broker", null, null));
    }

    @Test
    public void commonNameIsIgnoredOnceTheCertificateHasSanNames() {
        // CN совпадает с хостом, но в SAN другое имя: по RFC 6125 сертификат не годится
        assertFalse(BrokerSecurity.hostMatchesCertificate("broker", sans(dns("other.example.org")), "broker"));
        // SAN только по IP: DNS-имя из CN тоже не проходит
        assertFalse(BrokerSecurity.hostMatchesCertificate("broker", sans(ip("10.0.2.2")), "broker"));
    }

    @Test
    public void ipAddressIsNeverMatchedAgainstACommonNameOrADnsEntry() {
        assertFalse(BrokerSecurity.hostMatchesCertificate("10.0.2.2", null, "10.0.2.2"));
        assertFalse(BrokerSecurity.hostMatchesCertificate("10.0.2.2", sans(dns("10.0.2.2")), null));
    }

    @Test
    public void wildcardCoversExactlyOneLeftLabel() {
        Collection<List<?>> wildcard = sans(dns("*.example.org"));

        assertTrue(BrokerSecurity.hostMatchesCertificate("mqtt.example.org", wildcard, null));
        assertFalse("сам домен", BrokerSecurity.hostMatchesCertificate("example.org", wildcard, null));
        assertFalse("две метки", BrokerSecurity.hostMatchesCertificate("a.b.example.org", wildcard, null));
        assertFalse("чужой домен", BrokerSecurity.hostMatchesCertificate("mqtt.example.com", wildcard, null));
        assertFalse("подстановка на уровне TLD", BrokerSecurity.hostMatchesCertificate("example.org", sans(dns("*.org")), null));
        assertFalse("подстановка не в левой метке целиком", BrokerSecurity.hostMatchesCertificate("mqtt.example.org", sans(dns("m*.example.org")), null));
    }

    @Test
    public void malformedSanEntriesAreSkippedNotTrusted() {
        Collection<List<?>> broken = sans(Arrays.asList("not-a-type", "broker"), Collections.singletonList(2), dns("broker"));

        assertTrue(BrokerSecurity.hostMatchesCertificate("broker", broken, null));
        assertFalse(BrokerSecurity.hostMatchesCertificate("", broken, null));
        assertFalse(BrokerSecurity.hostMatchesCertificate(null, broken, "broker"));
    }

    @Test
    public void commonNameIsReadFromTheMostSpecificRdn() {
        assertEquals("broker", BrokerSecurity.commonName("CN=broker,O=Acme,C=US"));
        assertEquals("host.example.org", BrokerSecurity.commonName("O=Acme,CN=host.example.org"));
        assertEquals("a,b", BrokerSecurity.commonName("CN=a\\,b,O=x"));
        assertEquals("x", BrokerSecurity.commonName("cn=x"));
        assertNull(BrokerSecurity.commonName("O=Acme,C=US"));
        assertNull(BrokerSecurity.commonName(null));
    }

    @Test
    public void realCertificateIsCheckedAgainstItsOwnNames() throws Exception {
        X509Certificate certificate;
        try (InputStream in = BrokerSecurityTest.class.getResourceAsStream("/stand-ca.crt")) {
            assertNotNull("stand-ca.crt must be a test resource", in);
            certificate = (X509Certificate) CertificateFactory.getInstance("X.509")
                    .generateCertificate(new ByteArrayInputStream(readAll(in)));
        }

        assertFalse(BrokerSecurity.hostMatchesCertificate("attacker.example.org", certificate));
        assertFalse(BrokerSecurity.hostMatchesCertificate(null, certificate));
        assertFalse(BrokerSecurity.hostMatchesCertificate("broker", (X509Certificate) null));
    }

    // ---- параметры подключения -----------------------------------------------------------------

    @Test
    public void applyToTurnsHostnameVerificationOnEvenWithACustomCa() throws Exception {
        MqttConnectOptions options = new MqttConnectOptions();
        options.setHttpsHostnameVerificationEnabled(false);

        BrokerSecurity.of("app", "pw", null).applyTo(options);

        assertTrue(options.isHttpsHostnameVerificationEnabled());
    }

    private static byte[] readAll(InputStream in) throws IOException {
        return in.readAllBytes();
    }
}
