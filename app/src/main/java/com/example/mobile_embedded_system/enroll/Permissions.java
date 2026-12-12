package com.example.mobile_embedded_system.enroll;

/**
 * Права по роли. Чистые функции без Android-зависимостей: одно и то же правило применяется
 * и в UI (что показывать), и в слое отправки приказов (что разрешать). Неизвестная роль (null)
 * не получает никаких прав.
 */
public final class Permissions {

    private Permissions() {
    }

    public static boolean canDispatchOrders(Role role) {
        return role == Role.COMMANDER;
    }

    public static boolean canManageDevices(Role role) {
        return role == Role.COMMANDER;
    }

    public static boolean canEditHierarchy(Role role) {
        return role == Role.COMMANDER;
    }

    public static boolean canSeeUsersAndHierarchy(Role role) {
        return role == Role.COMMANDER;
    }

    /** Удалённая очистка устройства пока не поддерживается никем. */
    public static boolean canWipeRemotely(Role role) {
        return false;
    }
}
