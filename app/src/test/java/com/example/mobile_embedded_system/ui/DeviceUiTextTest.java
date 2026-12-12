package com.example.mobile_embedded_system.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.example.mobile_embedded_system.data.DeviceOpResult;
import com.example.mobile_embedded_system.domain.HierarchyNode;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

public class DeviceUiTextTest {

    private static final DeviceUiText.SubjectNames NAMES = id -> "ИМЯ(" + id + ")";
    private static final Pattern LATIN = Pattern.compile("[A-Za-z]");

    private static HierarchyNode node(long id, String name, HierarchyNode.NodeType type, Long userId) {
        return new HierarchyNode(id, name, type, null, userId, "p");
    }

    @Test
    public void duplicateSerialNamesTheCurrentHolder() {
        String text = DeviceUiText.describe(DeviceOpResult.duplicateSerial("102"), DeviceUiText.Op.REGISTER,
                99881100L, "ПЕТРОВ [1002]", NAMES);
        assertTrue(text, text.contains("99881100"));
        assertTrue("должно быть видно, за кем закреплён номер: " + text, text.contains("ИМЯ(102)"));
        assertTrue("подсказка про переназначение: " + text, text.contains("переназначение"));
    }

    @Test
    public void subjectAlreadyHasDeviceNamesTheOtherSerial() {
        String text = DeviceUiText.describe(DeviceOpResult.subjectAlreadyHasDevice(99881101L), DeviceUiText.Op.REGISTER,
                99881100L, "ПЕТРОВ [1002]", NAMES);
        assertTrue(text, text.contains("ПЕТРОВ [1002]"));
        assertTrue(text, text.contains("99881101"));
    }

    @Test
    public void duplicateForTheSameFighterSaysSoAndForAnotherPointsToReassign() {
        String sameHolder = DeviceUiText.describe(DeviceOpResult.duplicateSerial("1"),
                DeviceUiText.Op.REGISTER, 5L, NAMES.label("1"), NAMES);
        assertTrue(sameHolder, sameHolder.contains("за этим же бойцом"));
        String otherHolder = DeviceUiText.describe(DeviceOpResult.duplicateSerial("1"),
                DeviceUiText.Op.REGISTER, 5L, "Другой боец", NAMES);
        assertTrue(otherHolder, otherHolder.contains("переназначение"));
    }

    @Test
    public void everyStatusHasADistinctRussianMessage() {
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (DeviceOpResult.Status status : DeviceOpResult.Status.values()) {
            DeviceOpResult result;
            if (status == DeviceOpResult.Status.DUPLICATE_SERIAL) {
                result = DeviceOpResult.duplicateSerial("1");
            } else if (status == DeviceOpResult.Status.SUBJECT_ALREADY_HAS_DEVICE) {
                result = DeviceOpResult.subjectAlreadyHasDevice(7L);
            } else {
                result = DeviceOpResult.of(status);
            }
            String text = DeviceUiText.describe(result, DeviceUiText.Op.REGISTER, 5L, "X", NAMES);
            assertFalse(status + " без текста", text.isEmpty());
            assertFalse(status + " оставил английское имя статуса: " + text, text.contains(status.name()));
            assertTrue(status + ": повтор текста у другого статуса: " + text, seen.add(text));
        }
    }

    @Test
    public void invalidSerialMessageStatesTheRange() {
        String text = DeviceUiText.describe(DeviceOpResult.of(DeviceOpResult.Status.INVALID_SERIAL),
                DeviceUiText.Op.REGISTER, 0L, "", NAMES);
        assertTrue(text, text.contains("4294967295"));
    }

    @Test
    public void reassignSuccessSaysOldFramesStayWithTheOldFighter() {
        String text = DeviceUiText.describe(DeviceOpResult.of(DeviceOpResult.Status.OK), DeviceUiText.Op.REASSIGN,
                99881100L, "ИВАНОВ [1001]", NAMES);
        assertTrue(text, text.contains("переназначено"));
        assertTrue(text, text.contains("ИВАНОВ [1001]"));
    }

    @Test
    public void soldiersAreFlattenedInTreeOrderAndOnlyWithUserId() {
        HierarchyNode platoon = node(1, "ВЗВОД", HierarchyNode.NodeType.PLATOON, null);
        HierarchyNode squad = node(2, "ОТД", HierarchyNode.NodeType.SQUAD, null);
        HierarchyNode a = node(3, "алфа", HierarchyNode.NodeType.SOLDIER, 1001L);
        HierarchyNode noUser = node(4, "пустой", HierarchyNode.NodeType.SOLDIER, null);
        HierarchyNode b = node(5, "браво", HierarchyNode.NodeType.SOLDIER, 1002L);
        squad.addChild(a);
        squad.addChild(noUser);
        platoon.addChild(squad);
        platoon.addChild(b);

        List<HierarchyNode> soldiers = DeviceUiText.soldiers(Collections.singletonList(platoon));
        assertEquals(Arrays.asList(a, b), soldiers);
        assertTrue(DeviceUiText.soldiers(null).isEmpty());
    }

    @Test
    public void subjectLabelUpperCasesNameAndShowsUserId() {
        assertEquals("АЛФА [1001]", DeviceUiText.subjectLabel(node(3, " алфа ", HierarchyNode.NodeType.SOLDIER, 1001L)));
        assertEquals("БОЕЦ [7]", DeviceUiText.subjectLabel(node(3, "", HierarchyNode.NodeType.SOLDIER, 7L)));
    }

    @Test
    public void subjectLabelDoesNotDoubleIdAlreadyInName() {
        assertEquals("БОЕЦ [1001] • КОМАНДИР",
                DeviceUiText.subjectLabel(node(5, "Боец [1001] • Командир", HierarchyNode.NodeType.SOLDIER, 1001L)));
        // Чужой идентификатор в имени не считается: свой дописывается.
        assertEquals("БОЕЦ [1002] [1001]",
                DeviceUiText.subjectLabel(node(5, "Боец [1002]", HierarchyNode.NodeType.SOLDIER, 1001L)));
        // Подстрока другого числа не маскирует отсутствие своего: [11] не содержит [1].
        assertEquals("БОЕЦ [11] [1]",
                DeviceUiText.subjectLabel(node(5, "Боец [11]", HierarchyNode.NodeType.SOLDIER, 1L)));
    }

    @Test
    public void lastSeenAgeBuckets() {
        long now = 200_000_000L;
        assertEquals("нет сигнала", DeviceUiText.lastSeenAge(0L, now));
        assertEquals("только что", DeviceUiText.lastSeenAge(now - 2_000L, now));
        assertEquals("только что", DeviceUiText.lastSeenAge(now + 5_000L, now));
        assertEquals("30 с назад", DeviceUiText.lastSeenAge(now - 30_000L, now));
        assertEquals("3 мин назад", DeviceUiText.lastSeenAge(now - 190_000L, now));
        assertEquals("2 ч назад", DeviceUiText.lastSeenAge(now - 2 * 3600_000L - 5, now));
        assertEquals("1 сут назад", DeviceUiText.lastSeenAge(now - 86_400_000L, now));
        assertFalse(LATIN.matcher(DeviceUiText.lastSeenAge(now - 190_000L, now)).find());
    }
}
