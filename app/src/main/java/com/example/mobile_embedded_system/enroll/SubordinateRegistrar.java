package com.example.mobile_embedded_system.enroll;

import com.example.mobile_embedded_system.data.DeviceOpResult;
import com.example.mobile_embedded_system.domain.HierarchyNode;
import com.example.mobile_embedded_system.domain.UnitHierarchyManager;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * Вносит подчинённого в дерево командира и закрепляет за ним устройство: узел {@code SOLDIER} с {@code userId} под
 * выбранным родителем (по умолчанию под узлом самого командира), затем серийный номер через {@link DeviceRegistrar}.
 * Если устройство не закрепилось, узел убирается: в дереве не остаётся бойца без устройства, которого код не
 * подключил бы. Общая часть выпуска кода ({@link EnrollmentIssuer#registerIssued}) и применения состава
 * ({@link RosterApplier}).
 */
public final class SubordinateRegistrar {

    public enum Status {
        /** Узел добавлен, устройство закреплено. */
        ADDED,
        /** Боец с таким userId уже есть в дереве; ничего не менялось. */
        USER_EXISTS,
        /** Родитель не найден, или у владельца приложения нет узла (дерево ещё не загружено). */
        NO_PARENT,
        /** Роль не разрешает править дерево. */
        NOT_ALLOWED,
        /** Устройство не закрепилось (причина в {@link Outcome#getDevice()}); узел убран. */
        DEVICE_REFUSED
    }

    /** Итог одной регистрации. {@code node} задан только при {@link Status#ADDED}. */
    public static final class Outcome {
        private final Status status;
        private final HierarchyNode node;
        private final DeviceOpResult device;

        private Outcome(Status status, HierarchyNode node, DeviceOpResult device) {
            this.status = status;
            this.node = node;
            this.device = device;
        }

        public Status getStatus() {
            return status;
        }

        public boolean isOk() {
            return status == Status.ADDED;
        }

        /** Добавленный узел при {@link Status#ADDED}, иначе null. */
        public HierarchyNode getNode() {
            return node;
        }

        /** Результат закрепления устройства; null, если до него не дошло. */
        public DeviceOpResult getDevice() {
            return device;
        }

        @Override
        public String toString() {
            return "Outcome{" + status + (device != null ? ", " + device : "") + "}";
        }
    }

    private final UnitHierarchyManager hierarchy;
    private final DeviceRegistrar devices;

    public SubordinateRegistrar(UnitHierarchyManager hierarchy, DeviceRegistrar devices) {
        this.hierarchy = Objects.requireNonNull(hierarchy, "hierarchy");
        this.devices = Objects.requireNonNull(devices, "devices");
    }

    /**
     * @param parentNodeId id узла-родителя; null - под узел владельца приложения
     * @param done         вызывается ровно один раз, в том числе синхронно при раннем отказе
     */
    public void register(long userId, long serial, Long parentNodeId, Consumer<Outcome> done) {
        if (hierarchy.findNodeByUserId(userId) != null) {
            done.accept(new Outcome(Status.USER_EXISTS, null, null));
            return;
        }
        Long parentId;
        try {
            parentId = parentNodeId != null ? parentNodeId : ownNodeId();
        } catch (SecurityException e) {
            done.accept(new Outcome(Status.NOT_ALLOWED, null, null));
            return;
        }
        if (parentId == null || hierarchy.findNodeById(parentId) == null) {
            done.accept(new Outcome(Status.NO_PARENT, null, null));
            return;
        }
        final HierarchyNode node;
        try {
            node = hierarchy.addNode("Боец [" + userId + "]", HierarchyNode.NodeType.SOLDIER, parentId, userId);
        } catch (SecurityException e) {
            done.accept(new Outcome(Status.NOT_ALLOWED, null, null));
            return;
        } catch (IllegalArgumentException e) {
            done.accept(new Outcome(Status.NO_PARENT, null, null));
            return;
        }
        devices.register(hierarchy.getCurrentNetworkId(), serial, String.valueOf(node.getId()), result -> {
            if (result.isOk()) {
                done.accept(new Outcome(Status.ADDED, node, result));
            } else {
                hierarchy.removeNode(node.getId());
                done.accept(new Outcome(Status.DEVICE_REFUSED, null, result));
            }
        });
    }

    /** Узел владельца; в сети, где его ещё нет, создаётся (D-2), если роль может править дерево. */
    private Long ownNodeId() {
        HierarchyNode own = hierarchy.ensureOwnNode();
        return own == null ? null : own.getId();
    }
}
