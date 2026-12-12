package com.example.mobile_embedded_system.domain.orders;

/**
 * Постоянное хранилище номеров sequence. Реализация обязана переживать перезапуск приложения.
 * Значение 0 означает «ничего ещё не было»: первый sequence в LMash v1 равен 1.
 */
public interface SequenceStore {

    /** Наибольший принятый sequence от источника в сети; 0, если от него ещё ничего не принято. */
    long highWater(String networkId, String source);

    void setHighWater(String networkId, String source, long seq);

    /** Последний выданный нами sequence в сети; 0, если ничего не выдавали. */
    long lastOutbound(String networkId);

    void setLastOutbound(String networkId, long seq);

    /**
     * Забывает ВСЕ принятые high-water сети (от любых источников). Исходящий счётчик не трогает: он
     * монотонен и между подключениями. Нужен при (пере)подключении к сети: переустановленный партнёр
     * начинает нумерацию заново, а перечислить его источники хранилище снаружи не умеет.
     *
     * <p>Реализации, которые хранят принятые sequence, ОБЯЗАНЫ переопределить метод. Тело по умолчанию
     * (ничего не делает) оставлено только для нестойких хранилищ, где принятых sequence нет или они живут
     * до перезапуска процесса (внутренние InMemorySequenceStore транспортов считают только исходящие).
     */
    default void resetInbound(String networkId) {
    }
}
