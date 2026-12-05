package brokoli5191.claudechat.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import brokoli5191.claudechat.model.ChatTurn;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SQLiteStorageTest {

    @TempDir Path dir;
    private final UUID max = UUID.randomUUID();
    private final UUID sanax = UUID.randomUUID();

    @Test
    void blockListSurvivesReopenAndUnblocks() throws Exception {
        Path db = dir.resolve("b.db");
        try (SQLiteStorage s = new SQLiteStorage(db)) {
            s.block(max, "Max", 1);
            s.block(sanax, "_Sanax", 2);
        }
        try (SQLiteStorage s = new SQLiteStorage(db)) {
            assertEquals(2, s.loadBlocked().size());
            assertEquals(max, s.findUuidByName("max"));
            assertTrue(s.unblock(max));
            assertFalse(s.unblock(max));
            assertEquals(java.util.Map.of(sanax, "_Sanax"), s.loadBlocked());
            assertNull(s.findUuidByName("nobody"));
        }
    }

    @Test
    void deleteHistoryOnlyAffectsOnePlayer() throws Exception {
        try (SQLiteStorage s = new SQLiteStorage(dir.resolve("d.db"))) {
            s.append(max, "Max", new ChatTurn("a", "b"), 10, 0, 1);
            s.append(max, "Max", new ChatTurn("c", "d"), 10, 0, 2);
            s.append(sanax, "_Sanax", new ChatTurn("e", "f"), 10, 0, 3);
            assertEquals(2, s.deleteHistory(max));
            assertEquals(List.of(), s.load(max, 10));
            assertEquals(1, s.load(sanax, 10).size());
        }
    }

    @Test
    void requestLogTotalsAndRetention() throws Exception {
        long day = 86_400_000L;
        long now = 100 * day;
        try (SQLiteStorage s = new SQLiteStorage(dir.resolve("r.db"))) {
            var u = new brokoli5191.claudechat.model.UsageRecord(10, 5, 1, 2, 1);
            s.logRequest(now - 40 * day, max, "Max", "PUBLIC", "ANSWER", "old", "ok", u, 0.5, 30);
            s.logRequest(now - 2 * day, max, "Max", "PRIVATE", "ANSWER", "mid", "ok", u, 0.25, 30);
            s.logRequest(now, max, "Max", "PUBLIC", "REFUSE", "today", "local", u, 0.125, 30);
            s.logRequest(now, sanax, "_Sanax", "PUBLIC", "REFUSE", "x", "local", u, 0.0625, 30);
            // The first insert purged nothing yet (nowMillis - lastPurge) only after 1 hour.
            var all = s.totalsSince(max, 0);
            assertEquals(2, all.requests(), "the 40 day old row is purged on the first hourly sweep");
            assertEquals(0.375, all.costUsd(), 1e-9);
            assertEquals(20, all.inputTokens());
            assertEquals(2, all.webSearches());
            var today = s.totalsSince(max, now - day);
            assertEquals(1, today.requests());
            var rows = s.totalsByPlayer(now - day, now - 30 * day);
            assertEquals(2, rows.size());
            assertEquals("Max", rows.get(0).name());
            assertEquals(1, rows.get(0).requestsToday());
            assertEquals(0.125, rows.get(0).costToday(), 1e-9);
            assertEquals(2, rows.get(0).requests30());
            assertEquals(0.375, rows.get(0).cost30(), 1e-9);
            assertTrue(s.sizeBytes() > 0);
        }
    }

    @Test
    void historySurvivesReopen() throws Exception {
        Path db = dir.resolve("h.db");
        try (SQLiteStorage s = new SQLiteStorage(db)) {
            s.append(max, "Max", new ChatTurn("hi", "na"), 10, 0, 1000);
            s.append(max, "Max", new ChatTurn("hey", "ja\nwas"), 10, 0, 2000);
        }
        try (SQLiteStorage s = new SQLiteStorage(db)) {
            assertEquals(
                    List.of(new ChatTurn("hi", "na"), new ChatTurn("hey", "ja\nwas")),
                    s.load(max, 10));
        }
    }

    @Test
    void playersAreSeparatedAndNameIsUpdated() throws Exception {
        try (SQLiteStorage s = new SQLiteStorage(dir.resolve("h.db"))) {
            s.append(max, "Max", new ChatTurn("a", "b"), 10, 0, 1);
            s.append(sanax, "_Sanax", new ChatTurn("c", "d"), 10, 0, 2);
            s.append(max, "Maxi", new ChatTurn("e", "f"), 10, 0, 3);
            assertEquals(2, s.load(max, 10).size());
            assertEquals(List.of(new ChatTurn("c", "d")), s.load(sanax, 10));
            assertEquals("Maxi", s.lastName(max));
        }
    }

    @Test
    void trimsToNewestPairsPerPlayer() throws Exception {
        try (SQLiteStorage s = new SQLiteStorage(dir.resolve("h.db"))) {
            for (int i = 0; i < 15; i++) {
                s.append(max, "Max", new ChatTurn("u" + i, "a" + i), 10, 0, i);
            }
            s.append(sanax, "_Sanax", new ChatTurn("x", "y"), 10, 0, 99);
            List<ChatTurn> h = s.load(max, 10);
            assertEquals(10, h.size());
            assertEquals("u5", h.get(0).user());
            assertEquals("u14", h.get(9).user());
            assertEquals(1, s.load(sanax, 10).size());
        }
    }

    @Test
    void retentionDropsOldPairsOnlyWhenEnabled() throws Exception {
        long day = 86_400_000L;
        try (SQLiteStorage s = new SQLiteStorage(dir.resolve("h.db"))) {
            s.append(max, "Max", new ChatTurn("old", "x"), 10, 0, 0);
            s.append(max, "Max", new ChatTurn("new", "x"), 10, 0, 100 * day);
            assertEquals(2, s.load(max, 10).size());
            s.append(max, "Max", new ChatTurn("newer", "x"), 10, 30, 101 * day);
            assertEquals(2, s.load(max, 10).size());
        }
    }

    @Test
    void failedWriteRollsBackEverything() throws Exception {
        try (SQLiteStorage s = new SQLiteStorage(dir.resolve("h.db"))) {
            s.append(max, "Max", new ChatTurn("a", "b"), 10, 0, 1);
            // NOT NULL violation on the turn insert, after the player upsert succeeded.
            assertThrows(
                    SQLException.class,
                    () -> s.append(max, "Renamed", new ChatTurn("c", null), 10, 0, 2));
            assertEquals(List.of(new ChatTurn("a", "b")), s.load(max, 10));
            assertEquals("Max", s.lastName(max));
            // The connection is usable afterwards.
            s.append(max, "Max", new ChatTurn("d", "e"), 10, 0, 3);
            assertEquals(2, s.load(max, 10).size());
        }
    }

    @Test
    void oldRequestLogGetsOutcomeColumnAndKeepsRows() throws Exception {
        Path db = dir.resolve("old.db");
        String url = "jdbc:sqlite:" + db.toAbsolutePath();
        try (var c = java.sql.DriverManager.getConnection(url);
                var st = c.createStatement()) {
            st.execute(
                    "CREATE TABLE request_log (id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER NOT NULL,"
                            + " uuid TEXT NOT NULL, name TEXT NOT NULL, channel TEXT NOT NULL,"
                            + " mode TEXT NOT NULL, request TEXT NOT NULL,"
                            + " input_tokens INTEGER NOT NULL DEFAULT 0,"
                            + " output_tokens INTEGER NOT NULL DEFAULT 0,"
                            + " cache_read_tokens INTEGER NOT NULL DEFAULT 0,"
                            + " cache_write_tokens INTEGER NOT NULL DEFAULT 0,"
                            + " web_searches INTEGER NOT NULL DEFAULT 0,"
                            + " cost_usd REAL NOT NULL DEFAULT 0)");
            st.execute(
                    "INSERT INTO request_log (ts, uuid, name, channel, mode, request) VALUES"
                            + " (1, 'u', 'Max', 'PUBLIC', 'ANSWER', 'old row')");
        }
        var u = new brokoli5191.claudechat.model.UsageRecord(1, 1, 0, 0, 0);
        try (SQLiteStorage s = new SQLiteStorage(db)) {
            s.logRequest(5, max, "Max", "PUBLIC", "ANSWER", "new", "error_timeout", u, 0, 0);
        }
        // Opening a migrated database again must not fail.
        try (SQLiteStorage s = new SQLiteStorage(db);
                var c = java.sql.DriverManager.getConnection(url);
                var st = c.createStatement();
                var rs = st.executeQuery("SELECT request, outcome FROM request_log ORDER BY id")) {
            assertTrue(rs.next());
            assertEquals("old row", rs.getString(1));
            assertEquals("ok", rs.getString(2));
            assertTrue(rs.next());
            assertEquals("error_timeout", rs.getString(2));
        }
    }
}
