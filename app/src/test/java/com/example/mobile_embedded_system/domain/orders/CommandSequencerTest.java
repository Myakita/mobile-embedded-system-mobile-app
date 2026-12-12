package com.example.mobile_embedded_system.domain.orders;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class CommandSequencerTest {

    private static final String NET = "mesh-a";
    private static final long MAX = 4_294_967_295L;

    private static class MemoryStore implements SequenceStore {
        final Map<String, Long> outbound = new HashMap<>();
        final List<Long> writes = new ArrayList<>();

        @Override
        public long highWater(String networkId, String source) {
            return 0L;
        }

        @Override
        public void setHighWater(String networkId, String source, long seq) {
        }

        @Override
        public long lastOutbound(String networkId) {
            return outbound.getOrDefault(networkId, 0L);
        }

        @Override
        public void setLastOutbound(String networkId, long seq) {
            writes.add(seq);
            outbound.put(networkId, seq);
        }
    }

    private static void assertReason(CommandSequencer.Reason expected, CommandSequencer sequencer) {
        try {
            sequencer.next(NET);
            fail("expected " + expected);
        } catch (CommandSequencer.SequenceException e) {
            assertEquals(expected, e.getReason());
        }
    }

    // ---- Общие векторы (protocol/vectors/sequence/sequence-v1.json) ----

    @Test
    public void sharedSequenceVectors() throws Exception {
        String dir = System.getProperty("protocolVectors");
        assertNotNull("Не задано системное свойство protocolVectors", dir);
        String text = new String(Files.readAllBytes(new File(dir, "sequence/sequence-v1.json").toPath()),
                StandardCharsets.UTF_8);
        Matcher records = Pattern.compile("\\{[^{}]*\\}").matcher(text);

        int seen = 0;
        while (records.find()) {
            String record = records.group();
            seen++;
            String name = field(record, "name");
            String stored = field(record, "stored");
            String expectedNext = field(record, "next");
            String expectedError = field(record, "error");
            assertNotNull("в записи нет name: " + record, name);
            assertNotNull("в записи нет stored: " + name, stored);

            final MemoryStore store = new MemoryStore();
            SequenceStore source = store;
            if ("null".equals(stored)) {
                // нет сохранённого значения: хранилище отдаёт 0 («ничего не выдавали»)
            } else if (isInteger(stored)) {
                store.outbound.put(NET, Long.parseLong(stored));
            } else {
                // значение не число: хранилище не читается
                source = new MemoryStore() {
                    @Override
                    public long lastOutbound(String networkId) {
                        throw new IllegalStateException("unreadable: " + stored);
                    }
                };
            }
            CommandSequencer sequencer = new CommandSequencer(source);

            if (expectedError != null) {
                try {
                    sequencer.next(NET);
                    fail(name + ": expected " + expectedError);
                } catch (CommandSequencer.SequenceException e) {
                    assertEquals(name, CommandSequencer.Reason.valueOf(expectedError), e.getReason());
                }
                assertEquals(name + ": при ошибке ничего не записывается", 0, store.writes.size());
            } else {
                assertNotNull(name + ": нет ни next, ни error", expectedNext);
                long expected = Long.parseLong(expectedNext);
                assertEquals(name, expected, sequencer.next(NET));
                assertEquals(name + ": значение записано", expected, store.lastOutbound(NET));
            }
        }
        assertEquals("Ожидалось 6 записей в sequence-v1.json", 6, seen);
    }

    private static String field(String record, String name) {
        Matcher m = Pattern.compile("\"" + name + "\"\\s*:\\s*\"?([^\",}\\s]+)\"?").matcher(record);
        return m.find() ? m.group(1) : null;
    }

    private static boolean isInteger(String value) {
        return value.matches("-?\\d+");
    }

    // ---- Правило нумерации ----

    @Test
    public void firstValueIsOneAndTheRestCountUpByOne() {
        CommandSequencer s = new CommandSequencer(new MemoryStore());
        assertEquals(1L, s.next(NET));
        assertEquals(2L, s.next(NET));
        assertEquals(3L, s.next(NET));
    }

    @Test
    public void valueDoesNotDependOnTheWallClock() {
        // Раньше первое значение брали из секунд часов (~1.7e9). Теперь только счётчик: после трёх выдач — 3.
        CommandSequencer s = new CommandSequencer(new MemoryStore());
        s.next(NET);
        s.next(NET);
        assertEquals(3L, s.next(NET));
    }

    @Test
    public void valueIsPersistedBeforeNextReturns() {
        MemoryStore store = new MemoryStore();
        long value = new CommandSequencer(store).next(NET);
        assertEquals(1L, value);
        assertEquals(1, store.writes.size());
        assertEquals(value, (long) store.writes.get(0));
        assertEquals(value, store.lastOutbound(NET));
    }

    @Test
    public void failedWriteDoesNotHandOutANumber() {
        MemoryStore failing = new MemoryStore() {
            @Override
            public void setLastOutbound(String networkId, long seq) {
                throw new IllegalStateException("disk full");
            }
        };
        try {
            new CommandSequencer(failing).next(NET);
            fail("number must not be returned when it could not be persisted");
        } catch (IllegalStateException expected) {
            assertEquals(0L, failing.lastOutbound(NET));
        }
    }

    @Test
    public void neverRepeatsAcrossRestart() {
        MemoryStore store = new MemoryStore();
        long first = new CommandSequencer(store).next(NET);
        // «перезапуск»: новый секвенсор над тем же хранилищем
        CommandSequencer restarted = new CommandSequencer(store);
        long second = restarted.next(NET);
        long third = restarted.next(NET);
        assertEquals(first + 1, second);
        assertEquals(second + 1, third);
    }

    @Test
    public void networksAreNumberedIndependently() {
        MemoryStore store = new MemoryStore();
        store.setLastOutbound("mesh-b", 1_000L);
        CommandSequencer s = new CommandSequencer(store);
        assertEquals(1L, s.next(NET));
        assertEquals(1_001L, s.next("mesh-b"));
        assertEquals(2L, s.next(NET));
    }

    // ---- Границы диапазона ----

    @Test
    public void lastValueOfTheRangeIsIssuedThenExhausted() {
        MemoryStore store = new MemoryStore();
        store.setLastOutbound(NET, MAX - 1);
        CommandSequencer s = new CommandSequencer(store);
        assertEquals(MAX, s.next(NET));
        assertReason(CommandSequencer.Reason.SEQUENCE_EXHAUSTED, s);
        assertEquals("переполнения нет, счётчик не сбрасывается", MAX, store.lastOutbound(NET));
    }

    @Test
    public void exhaustedStoreIsRejectedAndNotWrittenTo() {
        MemoryStore store = new MemoryStore();
        store.outbound.put(NET, MAX);
        assertReason(CommandSequencer.Reason.SEQUENCE_EXHAUSTED, new CommandSequencer(store));
        assertEquals(0, store.writes.size());
        assertEquals(MAX, store.lastOutbound(NET));
    }

    @Test
    public void outOfRangeStoredValueIsStoreErrorAndNumberingDoesNotRestart() {
        for (long bad : new long[]{-1L, MAX + 1L, Long.MAX_VALUE}) {
            MemoryStore store = new MemoryStore();
            store.outbound.put(NET, bad);
            assertReason(CommandSequencer.Reason.SEQUENCE_STORE_ERROR, new CommandSequencer(store));
            assertEquals(bad, store.lastOutbound(NET));
            assertEquals(0, store.writes.size());
        }
    }

    @Test
    public void unreadableStoreIsStoreErrorAndNothingIsWritten() {
        final List<Long> writes = new ArrayList<>();
        SequenceStore broken = new MemoryStore() {
            @Override
            public long lastOutbound(String networkId) {
                throw new IllegalStateException("cannot read");
            }

            @Override
            public void setLastOutbound(String networkId, long seq) {
                writes.add(seq);
            }
        };
        assertReason(CommandSequencer.Reason.SEQUENCE_STORE_ERROR, new CommandSequencer(broken));
        assertEquals(0, writes.size());
    }
}
