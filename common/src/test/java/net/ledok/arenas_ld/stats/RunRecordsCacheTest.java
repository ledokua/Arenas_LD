package net.ledok.arenas_ld.stats;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 4.61.0 (audit M17): the finished-run cache is bounded by records and by events. */
class RunRecordsCacheTest {
    private static RunRecord record(int events) {
        RunRecord record = new RunRecord();
        RunRecord.Player p = new RunRecord.Player();
        for (int i = 0; i < events; i++) {
            p.events.add(new ArrayList<>(List.of(i)));
        }
        record.players.add(p);
        return record;
    }

    private static void put(LinkedHashMap<String, RunRecord> cache, String id, int events, int max, long maxEvents) {
        cache.put(id, record(events));
        RunRecords.trimRecent(cache, id, max, maxEvents);
    }

    @Test
    void keepsTheNewestRecords() {
        LinkedHashMap<String, RunRecord> cache = new LinkedHashMap<>(16, 0.75f, true);
        for (int i = 0; i < 12; i++) {
            put(cache, "r" + i, 10, 8, 1_000_000);
        }
        assertEquals(8, cache.size());
        assertTrue(cache.containsKey("r11") && cache.containsKey("r4") && !cache.containsKey("r3"));
    }

    @Test
    void capsTheEventsButKeepsTheNewest() {
        LinkedHashMap<String, RunRecord> cache = new LinkedHashMap<>(16, 0.75f, true);
        put(cache, "a", 400, 8, 1_000);
        put(cache, "b", 400, 8, 1_000);
        cache.get("a"); // opened again: now the most recent
        put(cache, "c", 400, 8, 1_000);
        assertEquals(List.of("a", "c"), new ArrayList<>(cache.keySet()));
        put(cache, "huge", 5_000, 8, 1_000);
        assertEquals(List.of("huge"), new ArrayList<>(cache.keySet()));
    }
}
