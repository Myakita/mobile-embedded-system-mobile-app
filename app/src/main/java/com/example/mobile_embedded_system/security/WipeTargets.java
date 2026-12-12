package com.example.mobile_embedded_system.security;

/**
 * Что именно стирает {@link WipeManager}. Каждый метод отвечает за один шаг и обязан быть идемпотентным:
 * повторный вызов, когда стирать уже нечего, завершается без исключения. Ошибка шага выбрасывается
 * исключением; {@link WipeManager} запишет её в отчёт и всё равно выполнит остальные шаги.
 * <p>
 * Порядок вызова задаёт {@link WipeManager.Step}, а не реализация.
 */
public interface WipeTargets {

    /** Остановить MQTT и прямой канал, чтобы они не писали в БД и не доставали ключи во время стирания. */
    void stopTransports() throws Exception;

    /** Закрыть общий экземпляр БД, чтобы файл можно было удалять. */
    void closeDatabase() throws Exception;

    /** Удалить файлы БД вместе с -wal/-shm/-journal. */
    void deleteDatabase() throws Exception;

    /** Удалить ключи сетей, парольную фразу БД и ключ-обёртку Keystore. */
    void deleteKeys() throws Exception;

    /** Очистить и удалить все файлы SharedPreferences приложения. */
    void clearPreferences() throws Exception;

    /** Удалить файлы во внешнем каталоге приложения: файлы стенда и экспортированные треки. */
    void deleteExternalFiles() throws Exception;

    /** Очистить внутренние и внешние кеши. */
    void clearCaches() throws Exception;

    /** Убрать показанные уведомления (в них могут быть тексты приказов). */
    void cancelNotifications() throws Exception;
}
