package com.example.mobile_embedded_system.enroll;

/**
 * Роль владельца приложения в сети. Код роли входит в код подключения (enrollment), поэтому
 * числа менять нельзя: старые коды перестанут читаться.
 */
public enum Role {
    COMMANDER(1),
    FIGHTER(2);

    private final int code;

    Role(int code) {
        this.code = code;
    }

    public int getCode() {
        return code;
    }

    /**
     * @return роль по коду или null, если такого кода нет
     */
    public static Role fromCode(int code) {
        for (Role role : values()) {
            if (role.code == code) {
                return role;
            }
        }
        return null;
    }
}
