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

    /**
     * Удалённое стирание устройства подчинённого (команда WIPE). Право командира; токен бойца и положение
     * в дереве проверяются отдельно (слой отправки приказов).
     */
    public static boolean canWipeRemotely(Role role) {
        return role == Role.COMMANDER;
    }

    /** Выпуск кодов подключения (MES2) бойцам и подкомандирам из приложения. */
    public static boolean canIssueEnrollmentCodes(Role role) {
        return role == Role.COMMANDER;
    }
}
