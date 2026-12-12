package com.example.mobile_embedded_system.enroll;

import java.util.Objects;

/**
 * Выпущенный код подключения MES2: сам код, секрет к нему (передаётся ДРУГИМ каналом, в QR не кладётся) и то, что
 * в код вписано. Неизменяемое значение. Код и секрет - это ключ сети в зашифрованном виде и пароль к нему, поэтому
 * {@link #toString()} их не показывает: выпущенный код не должен попасть в лог.
 */
public final class IssuedCode {

    private final String code;
    private final String secret;
    private final long expiresAtMs;
    private final long userId;
    private final long serial;
    private final Role role;
    private final String relPath;
    private final String path;

    IssuedCode(String code, String secret, long expiresAtMs, long userId, long serial, Role role,
               String relPath, String path) {
        this.code = Objects.requireNonNull(code, "code");
        this.secret = Objects.requireNonNull(secret, "secret");
        this.expiresAtMs = expiresAtMs;
        this.userId = userId;
        this.serial = serial;
        this.role = Objects.requireNonNull(role, "role");
        this.relPath = Objects.requireNonNull(relPath, "relPath");
        this.path = Objects.requireNonNull(path, "path");
    }

    /** Текст кода {@code MES2.…} (для показа и для QR). */
    public String getCode() {
        return code;
    }

    /** Секрет вида {@code XXXX-XXXX-XXXX}: сообщается получателю отдельно от кода. */
    public String getSecret() {
        return secret;
    }

    /** Момент, с которого код недействителен (мс от эпохи). */
    public long getExpiresAtMs() {
        return expiresAtMs;
    }

    public long getUserId() {
        return userId;
    }

    /** Серийный номер устройства получателя, uint32. */
    public long getSerial() {
        return serial;
    }

    public Role getRole() {
        return role;
    }

    /** Путь относительно узла выпустившего командира. */
    public String getRelPath() {
        return relPath;
    }

    /** Полный путь иерархии получателя (путь командира + относительный). */
    public String getPath() {
        return path;
    }

    @Override
    public String toString() {
        return "IssuedCode{userId=" + userId + ", role=" + role + ", path=" + path + "}";
    }
}
