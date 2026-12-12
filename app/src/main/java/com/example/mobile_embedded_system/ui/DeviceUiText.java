package com.example.mobile_embedded_system.ui;

import com.example.mobile_embedded_system.data.DeviceOpResult;
import com.example.mobile_embedded_system.data.DeviceSerial;
import com.example.mobile_embedded_system.domain.HierarchyNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Чистые (без Android) функции экрана устройств: русские формулировки отказов, подписи бойцов,
 * выбор бойцов из иерархии, возраст последнего сигнала.
 */
public final class DeviceUiText {

    /** Что именно делали: от этого зависит текст успеха. */
    public enum Op {
        REGISTER,
        REASSIGN
    }

    /** Подпись бойца по идентификатору субъекта (id узла иерархии). */
    public interface SubjectNames {
        String label(String subjectId);
    }

    private DeviceUiText() {
    }

    /**
     * «ИВАНОВ [1001]» или просто «БОЕЦ [1001]» без имени. Имена узлов по умолчанию уже содержат
     * идентификатор («Боец [1001] • Командир»): тогда второй раз его не дописываем.
     */
    public static String subjectLabel(HierarchyNode node) {
        String name = node.getName() != null && !node.getName().trim().isEmpty()
                ? node.getName().trim().toUpperCase(Locale.ROOT) : "БОЕЦ";
        Long userId = node.getUserId();
        if (userId == null) {
            return name;
        }
        String tag = "[" + userId + "]";
        return name.contains(tag) ? name : name + " " + tag;
    }

    /** Подпись для субъекта, которого нет в иерархии (удалён): показываем сырой идентификатор. */
    public static String unknownSubjectLabel(String subjectId) {
        return subjectId == null ? "—" : "боец вне иерархии (" + subjectId + ")";
    }

    /** Все узлы-бойцы с userId, в порядке обхода иерархии. Только их можно закрепить за устройством. */
    public static List<HierarchyNode> soldiers(List<HierarchyNode> roots) {
        List<HierarchyNode> out = new ArrayList<>();
        if (roots != null) {
            collectSoldiers(roots, out);
        }
        return out;
    }

    private static void collectSoldiers(List<HierarchyNode> nodes, List<HierarchyNode> out) {
        for (HierarchyNode node : nodes) {
            if (node.getType() == HierarchyNode.NodeType.SOLDIER && node.getUserId() != null && node.getUserId() > 0) {
                out.add(node);
            }
            collectSoldiers(node.getChildren(), out);
        }
    }

    /** Точная причина отказа (или подтверждение) по-русски. */
    public static String describe(DeviceOpResult result, Op op, long serial, String subjectLabel, SubjectNames names) {
        switch (result.status) {
            case OK:
                return op == Op.REGISTER
                        ? "Устройство № " + serial + " закреплено за бойцом " + subjectLabel + "."
                        : "Устройство № " + serial + " переназначено: " + subjectLabel + ". Прежние кадры остаются за прежним бойцом.";
            case DUPLICATE_SERIAL:
                if (result.conflictSubjectId != null && subjectLabel != null
                        && names.label(result.conflictSubjectId).equals(subjectLabel)) {
                    return "Серийный № " + serial + " уже зарегистрирован в этой сети за этим же бойцом "
                            + subjectLabel + ". Повторная регистрация не нужна.";
                }
                return "Серийный № " + serial + " уже зарегистрирован в этой сети за бойцом "
                        + names.label(result.conflictSubjectId)
                        + ". Чтобы передать устройство другому бойцу, используйте переназначение.";
            case SUBJECT_ALREADY_HAS_DEVICE:
                return "У бойца " + subjectLabel + " уже есть устройство № " + result.conflictSerial
                        + ". Одно основное устройство на бойца: сначала переназначьте то устройство другому бойцу.";
            case INVALID_SERIAL:
                return "Серийный № должен быть целым числом от 0 до " + DeviceSerial.MAX + ".";
            case UNKNOWN_SUBJECT:
                return "Боец не найден в иерархии этой сети. Добавьте его на экране «Иерархия».";
            case NOT_FOUND:
                return "Устройство № " + serial + " не зарегистрировано в этой сети: переназначать нечего. Сначала зарегистрируйте его.";
            case NOT_ALLOWED:
                return "Ваша роль не позволяет управлять устройствами. Это делает командир.";
            case ERROR:
            default:
                return "Не удалось сохранить: ошибка хранилища. Повторите действие.";
        }
    }

    /** Подпись возраста последнего сигнала: «только что», «5 с назад», «3 мин назад», «2 ч назад», «1 сут назад». */
    public static String lastSeenAge(long lastSeenMs, long nowMs) {
        if (lastSeenMs <= 0) {
            return "нет сигнала";
        }
        long sec = Math.max(0L, (nowMs - lastSeenMs) / 1000L);
        if (sec < 5) {
            return "только что";
        }
        if (sec < 60) {
            return sec + " с назад";
        }
        if (sec < 3600) {
            return (sec / 60) + " мин назад";
        }
        if (sec < 86400) {
            return (sec / 3600) + " ч назад";
        }
        return (sec / 86400) + " сут назад";
    }
}
