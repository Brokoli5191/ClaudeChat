package brokoli5191.claudechat.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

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
}
