package com.example.mobile_embedded_system.enroll;

import com.example.mobile_embedded_system.data.DeviceOpResult;

import java.util.function.Consumer;

/**
 * Закрепляет серийный номер за узлом иерархии (то же, что делает экран «Устройства»). Интерфейс нужен, чтобы
 * выпуск кодов и применение состава не зависели от ViewModel и БД: в приложении его реализует
 * {@link RepositoryDeviceRegistrar}, в тестах подставляется простая реализация.
 *
 * <p>Результат приходит в {@code done} ровно один раз, возможно с другого потока и возможно до возврата из метода.
 */
public interface DeviceRegistrar {

    /**
     * @param subjectId идентификатор узла иерархии ({@code String.valueOf(node.getId())})
     */
    void register(String networkId, long serial, String subjectId, Consumer<DeviceOpResult> done);
}
