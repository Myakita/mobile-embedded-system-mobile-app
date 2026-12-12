package com.example.mobile_embedded_system.enroll;

import com.example.mobile_embedded_system.data.DeviceOpResult;
import com.example.mobile_embedded_system.data.TelemetryRepository;
import com.example.mobile_embedded_system.data.local.DeviceEntity;

import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * {@link DeviceRegistrar} поверх {@link TelemetryRepository#registerDevice}: те же правила, что на экране «Устройства»
 * (серийный номер uint32, боец существует в иерархии, номер и боец ещё свободны). Регистрация идёт на потоке
 * исполнителя репозитория, он же исполняет сохранение дерева иерархии, поэтому устройство регистрируется уже после того,
 * как узел записан в БД.
 */
public final class RepositoryDeviceRegistrar implements DeviceRegistrar {

    private final TelemetryRepository repository;

    public RepositoryDeviceRegistrar(TelemetryRepository repository) {
        this.repository = Objects.requireNonNull(repository, "repository");
    }

    @Override
    public void register(String networkId, long serial, String subjectId, Consumer<DeviceOpResult> done) {
        DeviceEntity device = new DeviceEntity(UUID.randomUUID().toString(), networkId, serial, subjectId, 0L);
        repository.registerDevice(device, done::accept);
    }
}
