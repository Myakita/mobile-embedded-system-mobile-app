package com.example.mobile_embedded_system.domain;

import com.example.mobile_embedded_system.data.local.SubjectDao;
import com.example.mobile_embedded_system.data.local.SubjectEntity;
import com.example.mobile_embedded_system.data.local.TelemetryEntity;
import com.example.mobile_embedded_system.domain.network.MqttTopicBuilder;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;

/**
 * Менеджер дерева иерархии подразделений и перерасчёта MQTT ACL (ТЗ §1.8–1.12, §5.8–5.12).
 * Поддерживает сохранение и восстановление иерархии в локальной Room БД (US-14, AC-03.4).
 *
 * <p>Право командовать определяется только положением в дереве: командовать можно своими потомками
 * ({@link #isSubordinate}). Ни имя узла, ни конкретный userId прав не дают.
 *
 * <p>Владелец приложения (selfUserId из enrollment) задаётся {@link #attachSelf}: дерево по умолчанию тогда
 * строится с его узлом во главе демо-бойцов. Менеджер из {@link #detached} пуст и в БД не ходит, пока
 * владельца нет. Правки дерева можно закрыть {@link #setEditPermission}.
 */
public class UnitHierarchyManager {

    /** Демо-бойцы, подчинённые владельцу в дереве по умолчанию: userId и подпись. */
    private static final long[] DEMO_SUBORDINATE_USER_IDS = {1002L, 1003L};
    private static final String[] DEMO_SUBORDINATE_NAMES = {"Стрелок", "Санинструктор"};
    private static final String LEGACY_SEED_NETWORK = "mesh-a";

    public static class NodeSummary {
        public final int totalUnits;
        public final int onlineUnits;
        public final TacticalStatusEvaluator.Status worstStatus;

        public NodeSummary(int totalUnits, int onlineUnits, TacticalStatusEvaluator.Status worstStatus) {
            this.totalUnits = totalUnits;
            this.onlineUnits = onlineUnits;
            this.worstStatus = worstStatus;
        }
    }

    private final SubjectDao subjectDao;
    private final Executor executor;
    private final List<HierarchyNode> rootNodes = new ArrayList<>();
    private long nextNodeId = 100L;
    private String currentNetworkId = "mesh-a";
    /** Владелец приложения; null, пока не задан {@link #attachSelf}. */
    private Long selfUserId;
    /** Сеть, пустое дерево которой заполняется деревом по умолчанию. */
    private String seedNetworkId = LEGACY_SEED_NETWORK;
    /** null: правки разрешены (тесты, прежние вызовы). */
    private BooleanSupplier editPermission;
    /** true для {@link #detached}: пока нет владельца, дерево по умолчанию не строится. */
    private boolean ownerRequired;
    /** Дерево текущей сети уже построено (из БД или по умолчанию); пока идёт загрузка из БД, false. */
    private boolean loaded;

    public UnitHierarchyManager() {
        this(null, null);
    }

    public UnitHierarchyManager(SubjectDao subjectDao, Executor executor) {
        this(subjectDao, executor, true);
    }

    private UnitHierarchyManager(SubjectDao subjectDao, Executor executor, boolean seedNow) {
        this.subjectDao = subjectDao;
        this.executor = executor;
        if (seedNow) {
            initDefaultHierarchy();
            if (subjectDao != null && executor != null) {
                loadOrPersistFromDb();
            }
        }
    }

    /**
     * Пустой менеджер для неподключённого приложения: дерева нет, в БД ничего не читается и не пишется.
     * Дерево появляется после {@link #attachSelf}.
     */
    public static UnitHierarchyManager detached(SubjectDao subjectDao, Executor executor) {
        UnitHierarchyManager manager = new UnitHierarchyManager(subjectDao, executor, false);
        manager.ownerRequired = true;
        return manager;
    }

    /**
     * Задаёт владельца приложения и загружает сеть {@code networkId}. Если для этой сети в БД ничего нет,
     * строится дерево по умолчанию с одним узлом владельца (и сохраняется); у {@link #detached} менеджера демо-бойцов нет.
     */
    public synchronized void attachSelf(long selfUserId, String networkId) {
        this.selfUserId = selfUserId;
        this.seedNetworkId = networkId != null ? networkId : LEGACY_SEED_NETWORK;
        if (subjectDao != null && executor != null) {
            selectNetwork(this.seedNetworkId);
        } else {
            switchNetwork(this.seedNetworkId, null);
        }
    }

    /** Снимает владельца и очищает дерево в памяти; БД не трогает (стирание данных идёт отдельно). */
    public synchronized void detach() {
        selfUserId = null;
        seedNetworkId = LEGACY_SEED_NETWORK;
        ++loadGeneration;
        loaded = false;
        rootNodes.clear();
    }

    /** @return userId владельца или null, если он не задан */
    public synchronized Long getSelfUserId() {
        return selfUserId;
    }

    /**
     * Проверка права на правку дерева (addNode, moveNode, removeNode). null снимает проверку.
     * При отказе addNode бросает SecurityException, moveNode и removeNode возвращают false; БД не трогается.
     */
    public synchronized void setEditPermission(BooleanSupplier permission) {
        this.editPermission = permission;
    }

    private boolean editAllowed() {
        BooleanSupplier permission = editPermission;
        return permission == null || permission.getAsBoolean();
    }

    private void initDefaultHierarchy() {
        if (selfUserId != null) {
            initSelfRootedHierarchy(selfUserId);
            return;
        }
        HierarchyNode battalion = new HierarchyNode(1L, "1-й Батальон", HierarchyNode.NodeType.BATTALION, null, null, "BN1");
        HierarchyNode company = new HierarchyNode(2L, "2-я Рота", HierarchyNode.NodeType.COMPANY, 1L, null, "BN1/CO2");
        HierarchyNode platoon = new HierarchyNode(3L, "3-й Взвод", HierarchyNode.NodeType.PLATOON, 2L, null, "BN1/CO2/PL3");
        HierarchyNode squad = new HierarchyNode(4L, "1-е Отделение", HierarchyNode.NodeType.SQUAD, 3L, null, "BN1/CO2/PL3/SQ1");

        HierarchyNode u1001 = new HierarchyNode(5L, "Боец [1001] • Командир", HierarchyNode.NodeType.SOLDIER, 4L, 1001L, "BN1/CO2/PL3/SQ1/1001");
        HierarchyNode u1002 = new HierarchyNode(6L, "Боец [1002] • Стрелок", HierarchyNode.NodeType.SOLDIER, 4L, 1002L, "BN1/CO2/PL3/SQ1/1002");
        HierarchyNode u1003 = new HierarchyNode(7L, "Боец [1003] • Санинструктор", HierarchyNode.NodeType.SOLDIER, 4L, 1003L, "BN1/CO2/PL3/SQ1/1003");

        squad.addChild(u1001);
        squad.addChild(u1002);
        squad.addChild(u1003);

        platoon.addChild(squad);
        company.addChild(platoon);
        battalion.addChild(company);

        rootNodes.add(battalion);
    }

    /** Дерево по умолчанию для владельца: его узел в отделении, демо-бойцы — его потомки. */
    private void initSelfRootedHierarchy(long self) {
        HierarchyNode battalion = new HierarchyNode(1L, "1-й Батальон", HierarchyNode.NodeType.BATTALION, null, null, "BN1");
        HierarchyNode company = new HierarchyNode(2L, "2-я Рота", HierarchyNode.NodeType.COMPANY, 1L, null, "BN1/CO2");
        HierarchyNode platoon = new HierarchyNode(3L, "3-й Взвод", HierarchyNode.NodeType.PLATOON, 2L, null, "BN1/CO2/PL3");
        HierarchyNode squad = new HierarchyNode(4L, "1-е Отделение", HierarchyNode.NodeType.SQUAD, 3L, null, "BN1/CO2/PL3/SQ1");
        HierarchyNode owner = new HierarchyNode(5L, "Боец [" + self + "]", HierarchyNode.NodeType.SOLDIER, 4L, self,
                "BN1/CO2/PL3/SQ1/" + self);

        // Подключённому владельцу бойцов не навязываем: право командовать даёт только то, что он сам добавил
        // в дерево. Демо-бойцы остаются лишь у менеджера без владельца-обязательности (тесты, legacy).
        long nodeId = 6L;
        for (int i = 0; i < DEMO_SUBORDINATE_USER_IDS.length && !ownerRequired; i++) {
            long uid = DEMO_SUBORDINATE_USER_IDS[i];
            if (uid == self) {
                continue;
            }
            owner.addChild(new HierarchyNode(nodeId++, "Боец [" + uid + "] • " + DEMO_SUBORDINATE_NAMES[i],
                    HierarchyNode.NodeType.SOLDIER, 5L, uid, owner.getHierarchyPath() + "/" + uid));
        }

        squad.addChild(owner);
        platoon.addChild(squad);
        company.addChild(platoon);
        battalion.addChild(company);

        rootNodes.add(battalion);
    }

    private void loadOrPersistFromDb() {
        if (executor == null || subjectDao == null) return;
        selectNetwork(currentNetworkId);
    }

    private long loadGeneration;
    private Runnable onNetworkLoaded = () -> {};

    public synchronized void setOnNetworkLoaded(Runnable listener) {
        onNetworkLoaded = listener;
    }

    public synchronized void selectNetwork(String networkId) {
        currentNetworkId = networkId;
        rootNodes.clear();
        loaded = false;
        long generation = ++loadGeneration;
        executor.execute(() -> {
            List<SubjectEntity> subjects;
            try {
                subjects = subjectDao.getSubjectsForNetworkSync(networkId);
            } catch (RuntimeException e) {
                android.util.Log.e("UnitHierarchyManager", "Не удалось загрузить сеть " + networkId, e);
                return;
            }
            synchronized (this) {
                if (generation == loadGeneration) {
                    switchNetwork(networkId, subjects);
                    onNetworkLoaded.run();
                }
            }
        });
    }

    private synchronized void queueSnapshot() {
        if (subjectDao == null) return;
        List<SubjectEntity> entities = new ArrayList<>();
        collectEntitiesRecursive(rootNodes, entities);
        String network = currentNetworkId;
        executor.execute(() -> subjectDao.replaceNetwork(network, entities));
    }

    private void collectEntitiesRecursive(List<HierarchyNode> nodes, List<SubjectEntity> out) {
        for (HierarchyNode n : nodes) {
            out.add(new SubjectEntity(
                    String.valueOf(n.getId()),
                    this.currentNetworkId,
                    n.getUserId(),
                    n.getName(),
                    n.getParentId() != null ? String.valueOf(n.getParentId()) : null,
                    n.getType().name(),
                    n.getHierarchyPath()
            ));
            collectEntitiesRecursive(n.getChildren(), out);
        }
    }

    private synchronized void reconstructFromDb(List<SubjectEntity> list) {
        Map<Long, HierarchyNode> nodeMap = new HashMap<>();
        List<HierarchyNode> newRoots = new ArrayList<>();
        long maxId = 100L;

        for (SubjectEntity entity : list) {
            try {
                long id = Long.parseLong(entity.id);
                if (id >= maxId) {
                    maxId = id + 1;
                }
                HierarchyNode.NodeType type = HierarchyNode.NodeType.SOLDIER;
                if (entity.nodeType != null) {
                    try {
                        type = HierarchyNode.NodeType.valueOf(entity.nodeType);
                    } catch (Exception ignored) {}
                }
                Long parentId = entity.parentId != null ? Long.parseLong(entity.parentId) : null;
                Long userId = (entity.userId != null && entity.userId > 0) ? entity.userId : null;
                HierarchyNode node = new HierarchyNode(id, entity.name, type, parentId, userId, entity.hierarchyPath);
                nodeMap.put(id, node);
            } catch (Exception ignored) {}
        }

        for (HierarchyNode node : nodeMap.values()) {
            if (node.getParentId() != null && nodeMap.containsKey(node.getParentId())) {
                nodeMap.get(node.getParentId()).addChild(node);
            } else {
                newRoots.add(node);
            }
        }

        if (!newRoots.isEmpty()) {
            rootNodes.clear();
            rootNodes.addAll(newRoots);
            nextNodeId = maxId;
        }
    }

    public synchronized List<HierarchyNode> getRootNodes() {
        return rootNodes;
    }

    public synchronized List<Long> getAllUnitUserIds() {
        List<Long> userIds = new ArrayList<>();
        collectUserIdsRecursive(rootNodes, userIds);
        if (userIds.isEmpty() && subjectDao == null && !ownerRequired) {
            userIds.add(1001L);
            userIds.add(1002L);
            userIds.add(1003L);
        }
        return userIds;
    }

    private void collectUserIdsRecursive(List<HierarchyNode> nodes, List<Long> out) {
        for (HierarchyNode node : nodes) {
            if (node.getType() == HierarchyNode.NodeType.SOLDIER && node.getUserId() != null) {
                if (!out.contains(node.getUserId())) {
                    out.add(node.getUserId());
                }
            }
            collectUserIdsRecursive(node.getChildren(), out);
        }
    }

    public synchronized HierarchyNode findNodeById(long id) {
        return findNodeRecursive(rootNodes, id);
    }

    private HierarchyNode findNodeRecursive(List<HierarchyNode> nodes, long id) {
        for (HierarchyNode node : nodes) {
            if (node.getId() == id) return node;
            HierarchyNode found = findNodeRecursive(node.getChildren(), id);
            if (found != null) return found;
        }
        return null;
    }

    public synchronized HierarchyNode findNodeByUserId(long userId) {
        return findNodeByUserIdRecursive(rootNodes, userId);
    }

    private HierarchyNode findNodeByUserIdRecursive(List<HierarchyNode> nodes, long userId) {
        for (HierarchyNode node : nodes) {
            if (node.getType() == HierarchyNode.NodeType.SOLDIER && node.getUserId() != null && node.getUserId() == userId) {
                return node;
            }
            HierarchyNode found = findNodeByUserIdRecursive(node.getChildren(), userId);
            if (found != null) return found;
        }
        return null;
    }

    public synchronized org.json.JSONObject accessSnapshot() throws org.json.JSONException {
        org.json.JSONObject paths = new org.json.JSONObject();
        List<Long> users = new ArrayList<>();
        collectUserIdsRecursive(rootNodes, users);
        for (Long user : users) {
            paths.put(user.toString(), findNodeByUserId(user).getHierarchyPath());
        }
        return new org.json.JSONObject().put("network", currentNetworkId).put("userPaths", paths);
    }

    public synchronized String getCurrentNetworkId() {
        return currentNetworkId;
    }

    public synchronized void setCurrentNetworkId(String networkId) {
        this.currentNetworkId = networkId != null ? networkId : "mesh-a";
    }

    public synchronized void switchNetwork(String networkId, List<SubjectEntity> subjects) {
        this.currentNetworkId = networkId != null ? networkId : "mesh-a";
        rootNodes.clear();
        if (subjects != null && !subjects.isEmpty()) {
            reconstructFromDb(subjects);
        } else if (ownerRequired && selfUserId == null) {
            // владельца нет: дерево не строим
        } else if (seedNetworkId.equals(currentNetworkId) || "mesh-a".equals(currentNetworkId) || subjectDao == null) {
            initDefaultHierarchy();
            if (subjectDao != null && executor != null) {
                queueSnapshot();
            }
        }
        loaded = true;
    }

    /**
     * Узел владельца в текущей сети; если его нет, создаёт корневой (D-2: в только что созданной сети дерево
     * пусто, и без своего узла командир не мог ни добавить бойца, ни выпустить ему код). Вызывается только
     * действием правки (добавить бойца, выпустить код), а не при выборе сети: чужую сеть своим узлом не засоряем.
     * До конца загрузки из БД ничего не создаёт: узел, дописанный раньше времени, затёр бы сохранённое дерево.
     *
     * @return узел владельца или null, если владельца нет или дерево ещё грузится
     * @throws SecurityException если роль не позволяет править иерархию
     */
    public synchronized HierarchyNode ensureOwnNode() {
        if (selfUserId == null || !loaded) {
            return null;
        }
        HierarchyNode own = findNodeByUserId(selfUserId);
        if (own != null) {
            return own;
        }
        return addNode("Боец [" + selfUserId + "]", HierarchyNode.NodeType.SOLDIER, null, selfUserId);
    }

    public synchronized boolean isDescendant(long ancestorId, long checkId) {
        HierarchyNode ancestor = findNodeById(ancestorId);
        if (ancestor == null) return false;
        return isDescendantRecursive(ancestor.getChildren(), checkId);
    }

    private boolean isDescendantRecursive(List<HierarchyNode> children, long checkId) {
        for (HierarchyNode child : children) {
            if (child.getId() == checkId) return true;
            if (isDescendantRecursive(child.getChildren(), checkId)) return true;
        }
        return false;
    }

    /**
     * Валидация прав командного управления по иерархии (AC-02.2).
     * Разрешено только если target находится в поддереве superior (или это он сам); имя узла и userId прав не дают.
     */
    public synchronized boolean isSubordinate(long superiorUserId, long targetUserId) {
        if (superiorUserId == targetUserId) {
            return findNodeByUserId(superiorUserId) != null;
        }
        HierarchyNode superiorNode = findNodeByUserId(superiorUserId);
        HierarchyNode targetNode = findNodeByUserId(targetUserId);
        if (superiorNode == null || targetNode == null) {
            return false;
        }
        return isDescendant(superiorNode.getId(), targetNode.getId());
    }

    public synchronized HierarchyNode addNode(String name, HierarchyNode.NodeType type, Long parentId, Long userId) {
        if (!editAllowed()) {
            throw new SecurityException("Правка иерархии запрещена ролью");
        }
        HierarchyNode parent = null;
        if (parentId != null) {
            parent = findNodeById(parentId);
            if (parent == null) {
                throw new IllegalArgumentException("Родительский узел не найден: " + parentId);
            }
        }

        long id = nextNodeId++;
        String path;
        if (parent != null) {
            path = parent.getHierarchyPath() + "/" + (userId != null ? userId : id);
        } else {
            path = "NODE_" + id;
        }
        HierarchyNode node = new HierarchyNode(id, name, type, parentId, userId, path);
        if (parent != null) {
            parent.addChild(node);
        } else {
            rootNodes.add(node);
        }

        if (subjectDao != null && executor != null) {
            queueSnapshot();
        }

        return node;
    }

    /**
     * Перемещение узла с контролем циклических зависимостей (AC-02.1).
     */
    public synchronized boolean moveNode(long nodeId, Long newParentId) {
        if (!editAllowed()) return false;
        HierarchyNode node = findNodeById(nodeId);
        if (node == null) return false;

        if (newParentId != null) {
            if (newParentId == nodeId || isDescendant(nodeId, newParentId)) {
                throw new IllegalArgumentException("Циклическая иерархия отклонена (AC-02.1)");
            }
            HierarchyNode newParent = findNodeById(newParentId);
            if (newParent == null) {
                throw new IllegalArgumentException("Новый родительский узел не найден: " + newParentId);
            }
        }

        removeNodeRecursive(rootNodes, nodeId);
        node.setParentId(newParentId);

        if (newParentId != null) {
            HierarchyNode parent = findNodeById(newParentId);
            parent.addChild(node);
            node.setHierarchyPath(parent.getHierarchyPath() + "/" + (node.getUserId() != null ? node.getUserId() : node.getId()));
        } else {
            rootNodes.add(node);
            node.setHierarchyPath("NODE_" + node.getId());
        }

        refreshChildPaths(node);
        if (subjectDao != null && executor != null) {
            queueSnapshot();
        }
        return true;
    }

    private void refreshChildPaths(HierarchyNode parent) {
        for (HierarchyNode child : parent.getChildren()) {
            String path = child.getHierarchyPath();
            String segment = path == null || path.isEmpty() ? String.valueOf(child.getId())
                    : path.substring(path.lastIndexOf('/') + 1);
            child.setHierarchyPath(parent.getHierarchyPath() + "/" + segment);
            refreshChildPaths(child);
        }
    }

    public synchronized boolean removeNode(long id) {
        if (!editAllowed()) return false;
        boolean removed = removeNodeRecursive(rootNodes, id);
        if (removed && subjectDao != null && executor != null) {
            queueSnapshot();
        }
        return removed;
    }

    private boolean removeNodeRecursive(List<HierarchyNode> nodes, long id) {
        for (int i = 0; i < nodes.size(); i++) {
            if (nodes.get(i).getId() == id) {
                nodes.remove(i);
                return true;
            }
            if (removeNodeRecursive(nodes.get(i).getChildren(), id)) {
                return true;
            }
        }
        return false;
    }

    public String generateMqttTelemetryTopic(HierarchyNode node, String networkRoot) {
        return MqttTopicBuilder.buildSubtreeSubscriptionTopic(networkRoot, node.getHierarchyPath());
    }

    public NodeSummary evaluateNodeSummary(HierarchyNode node, Map<Long, TelemetryEntity> latestData) {
        int[] counts = new int[2]; // [0] = total, [1] = online
        TacticalStatusEvaluator.Status[] worst = new TacticalStatusEvaluator.Status[]{TacticalStatusEvaluator.Status.OK};
        long nowMs = System.currentTimeMillis();

        evaluateNodeRecursive(node, latestData, counts, worst, nowMs);
        return new NodeSummary(counts[0], counts[1], worst[0]);
    }

    private void evaluateNodeRecursive(HierarchyNode node, Map<Long, TelemetryEntity> latestData, int[] counts, TacticalStatusEvaluator.Status[] worst, long nowMs) {
        if (node.getType() == HierarchyNode.NodeType.SOLDIER && node.getUserId() != null) {
            counts[0]++;
            TelemetryEntity entity = latestData.get(node.getUserId());
            if (entity != null) {
                if (nowMs - entity.receivedAtMs < 120_000L) {
                    counts[1]++;
                }
                TacticalStatusEvaluator.Status status = TacticalStatusEvaluator.evaluate(entity.pulseBpm, entity.temperatureCelsius);
                if (status == TacticalStatusEvaluator.Status.CRITICAL) {
                    worst[0] = TacticalStatusEvaluator.Status.CRITICAL;
                } else if (status == TacticalStatusEvaluator.Status.WARNING && worst[0] != TacticalStatusEvaluator.Status.CRITICAL) {
                    worst[0] = TacticalStatusEvaluator.Status.WARNING;
                }
            }
        } else {
            for (HierarchyNode child : node.getChildren()) {
                evaluateNodeRecursive(child, latestData, counts, worst, nowMs);
            }
        }
    }
}
