package com.example.mobile_embedded_system.enroll;

import com.example.mobile_embedded_system.data.DeviceSerial;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Один подчинённый узел в составе, который код подключения MES2 доставляет командиру: кто (userId), на каком
 * устройстве (serial, uint32), где сидит относительно узла подключаемого командира ({@code relPath}, см.
 * {@link HierarchyPaths}) и какой он роли. Роль нужна, чтобы подчинённые подкомандира встали под его узел
 * (родителем становится командир с самым длинным путём-префиксом), а не плоским списком.
 *
 * <p>Неизменяемое значение; проверка полей отдельно ({@link #isValid}), чтобы разбор кода мог вернуть
 * {@code BAD_FIELD}, а не исключение.
 */
public final class RosterEntry {

    /** Верхняя граница числа записей: больше не поместится в код, а ячейка состава для командира - не сотни. */
    public static final int MAX_ENTRIES = 50;

    private final long userId;
    private final long serial;
    private final String relPath;
    private final Role role;

    public RosterEntry(long userId, long serial, String relPath, Role role) {
        this.userId = userId;
        this.serial = serial;
        this.relPath = Objects.requireNonNull(relPath, "relPath");
        this.role = Objects.requireNonNull(role, "role");
    }

    public long getUserId() {
        return userId;
    }

    /** Серийный номер устройства, uint32. */
    public long getSerial() {
        return serial;
    }

    /** Путь относительно узла командира, которому доставлен код; пустая строка - тот же путь. */
    public String getRelPath() {
        return relPath;
    }

    public Role getRole() {
        return role;
    }

    /** userId &gt; 0, серийный номер uint32, путь допустим. */
    public boolean isValid() {
        return userId > 0 && DeviceSerial.isValid(serial) && HierarchyPaths.isValidRelative(relPath);
    }

    /**
     * Весь состав: не больше {@link #MAX_ENTRIES} записей, каждая валидна, userId и серийные номера не повторяются.
     * Пустой состав допустим.
     */
    public static boolean isValidRoster(List<RosterEntry> roster) {
        if (roster == null || roster.size() > MAX_ENTRIES) {
            return false;
        }
        Set<Long> users = new HashSet<>();
        Set<Long> serials = new HashSet<>();
        for (RosterEntry entry : roster) {
            if (entry == null || !entry.isValid() || !users.add(entry.userId) || !serials.add(entry.serial)) {
                return false;
            }
        }
        return true;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        RosterEntry e = (RosterEntry) o;
        return userId == e.userId && serial == e.serial && role == e.role && relPath.equals(e.relPath);
    }

    @Override
    public int hashCode() {
        return Objects.hash(userId, serial, relPath, role);
    }

    @Override
    public String toString() {
        return "RosterEntry{userId=" + userId + ", role=" + role + ", relPath=" + relPath + "}";
    }
}
