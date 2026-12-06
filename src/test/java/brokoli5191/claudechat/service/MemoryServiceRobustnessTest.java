package brokoli5191.claudechat.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import brokoli5191.claudechat.config.PluginConfig;
import brokoli5191.claudechat.model.ChatTurn;
import brokoli5191.claudechat.storage.SQLiteStorage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Phase 9 scenarios: locked database and restart while work is pending. */
class MemoryServiceRobustnessTest {

    @TempDir Path dir;
    private final UUID max = UUID.randomUUID();
    private final List<String> warnings = Collections.synchronizedList(new ArrayList<>());

    private MemoryService service(Path db) throws Exception {
        PluginConfig.Memory mem = new PluginConfig.Memory(100, 0);
        return new MemoryService(new SQLiteStorage(db), () -> mem, warnings::add);
    }

    @Test
    void lockedDatabaseNeverBreaksTheReplyPath() throws Exception {
        Path db = dir.resolve("locked.db");
        try (MemoryService s = service(db)) {
            s.record(max, "Max", "vorher", "ok").get(10, TimeUnit.SECONDS);
            try (Connection other = DriverManager.getConnection("jdbc:sqlite:" + db);
                    Statement st = other.createStatement()) {
                st.execute("BEGIN EXCLUSIVE");
                // Reads and writes fail after the busy timeout, but the futures complete normally.
                assertEquals(List.of(), s.history(max).get(15, TimeUnit.SECONDS));
                s.record(max, "Max", "waehrend", "gesperrt").get(15, TimeUnit.SECONDS);
                assertFalse(warnings.isEmpty(), "the failure is logged");
                st.execute("ROLLBACK");
            }
            // After the lock is gone everything works again and the failed pair was not stored.
            List<ChatTurn> turns = s.history(max).get(10, TimeUnit.SECONDS);
            assertEquals(1, turns.size());
            assertEquals("vorher", turns.get(0).user());
            s.record(max, "Max", "danach", "ok").get(10, TimeUnit.SECONDS);
            assertEquals(2, s.history(max).get(10, TimeUnit.SECONDS).size());
        }
    }

    @Test
    void databaseThatCannotBeOpenedThrowsAtConstruction() throws Exception {
        Path notADb = dir.resolve("history.db");
        Files.writeString(notADb, "this is definitely not a sqlite file, " + "x".repeat(200));
        // The plugin catches this in onEnable and disables itself (logged as severe).
        assertThrows(Exception.class, () -> new SQLiteStorage(notADb));
        Path asDirectory = Files.createDirectory(dir.resolve("dir.db"));
        assertThrows(Exception.class, () -> new SQLiteStorage(asDirectory));
    }

    @Test
    void closeWaitsForPendingWritesSoARestartLosesNothing() throws Exception {
        Path db = dir.resolve("restart.db");
        MemoryService s = service(db);
        List<CompletableFuture<Void>> pending = new ArrayList<>();
        for (int i = 0; i < 20; i++) pending.add(s.record(max, "Max", "q" + i, "a" + i));
        s.close(); // plugin disable while writes are queued
        for (var f : pending) assertTrue(f.isDone());
        try (SQLiteStorage reopened = new SQLiteStorage(db)) {
            assertEquals(20, reopened.load(max, 100).size());
        }
    }

    @Test
    void recordAfterCloseDoesNotBlockOrWriteHalfAPair() throws Exception {
        Path db = dir.resolve("late.db");
        MemoryService s = service(db);
        s.close();
        // A request that finishes after onDisable must not hang. Either it throws the executor
        // rejection (callers catch RuntimeException) or it completes without storing anything.
        try {
            s.record(max, "Max", "spaet", "antwort").get(5, TimeUnit.SECONDS);
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // acceptable
        }
        try (SQLiteStorage reopened = new SQLiteStorage(db)) {
            assertEquals(List.of(), reopened.load(max, 10));
        }
    }

    @Test
    void addDailyUsageAfterCloseNeitherThrowsNorHangs() throws Exception {
        MemoryService s = service(dir.resolve("late-usage.db"));
        s.close();
        s.addDailyUsage("2026-12-05", new brokoli5191.claudechat.model.UsageRecord(1, 1, 0, 0, 0), 0.5)
                .get(5, TimeUnit.SECONDS);
    }
}
