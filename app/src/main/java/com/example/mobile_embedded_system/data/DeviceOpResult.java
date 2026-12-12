package com.example.mobile_embedded_system.data;

/**
 * Итог регистрации или переназначения устройства. Вместо boolean различает причины отказа,
 * чтобы экран мог назвать точную (кто занял серийный номер, какое устройство уже у бойца).
 */
public final class DeviceOpResult {

    public enum Status {
        /** Выполнено (в том числе повторная регистрация на того же бойца: ничего не меняется). */
        OK,
        /** Серийный номер уже зарегистрирован в этой сети на другого бойца (conflictSubjectId). */
        DUPLICATE_SERIAL,
        /** У бойца уже есть другое устройство (conflictSerial); одно основное устройство на бойца в сети. */
        SUBJECT_ALREADY_HAS_DEVICE,
        /** Серийный номер вне диапазона uint32. */
        INVALID_SERIAL,
        /** Боец не найден в иерархии сети или у узла нет идентификатора пользователя. */
        UNKNOWN_SUBJECT,
        /** Переназначение устройства, которого нет в сети: оно не создаётся молча. */
        NOT_FOUND,
        /** Роль владельца приложения не позволяет управлять устройствами. */
        NOT_ALLOWED,
        /** Сбой хранилища или недоступная БД. */
        ERROR
    }

    public final Status status;
    /** Заполнено при DUPLICATE_SERIAL: боец, за которым закреплён серийный номер. */
    public final String conflictSubjectId;
    /** Заполнено при SUBJECT_ALREADY_HAS_DEVICE: серийный номер уже закреплённого устройства. */
    public final Long conflictSerial;

    private DeviceOpResult(Status status, String conflictSubjectId, Long conflictSerial) {
        this.status = status;
        this.conflictSubjectId = conflictSubjectId;
        this.conflictSerial = conflictSerial;
    }

    public static DeviceOpResult of(Status status) {
        return new DeviceOpResult(status, null, null);
    }

    public static DeviceOpResult duplicateSerial(String holderSubjectId) {
        return new DeviceOpResult(Status.DUPLICATE_SERIAL, holderSubjectId, null);
    }

    public static DeviceOpResult subjectAlreadyHasDevice(long existingSerial) {
        return new DeviceOpResult(Status.SUBJECT_ALREADY_HAS_DEVICE, null, existingSerial);
    }

    public boolean isOk() {
        return status == Status.OK;
    }

    @Override
    public String toString() {
        return "DeviceOpResult{" + status
                + (conflictSubjectId != null ? ", holder=" + conflictSubjectId : "")
                + (conflictSerial != null ? ", serial=" + conflictSerial : "") + "}";
    }
}
