package brokoli5191.claudechat.service;

import brokoli5191.claudechat.config.PluginConfig;
import brokoli5191.claudechat.model.ChatTurn;
import brokoli5191.claudechat.storage.SQLiteStorage;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Private history (spec 6.1). All SQLite work runs on one dedicated thread, never the main thread. */
public final class MemoryService implements AutoCloseable {

    private final SQLiteStorage storage;
    private final Supplier<PluginConfig.Memory> config;
    private final Consumer<String> warn;
    private final Map<UUID, String> blocked = new ConcurrentHashMap<>();
    private final ExecutorService executor =
            Executors.newSingleThreadExecutor(
                    r -> {
                        Thread t = new Thread(r, "ClaudeChat-SQLite");
                        t.setDaemon(true);
                        return t;
                    });

    public MemoryService(
            SQLiteStorage storage, Supplier<PluginConfig.Memory> config, Consumer<String> warn) {
        this.storage = storage;
        this.config = config;
        this.warn = warn;
    }

    /** The player's history, oldest first. Completes with an empty list when the DB fails. */
    public CompletableFuture<List<ChatTurn>> history(UUID player) {
        int limit = config.get().privatePairs();
        return CompletableFuture.supplyAsync(
                        () -> {
                            try {
                                return storage.load(player, limit);
                            } catch (Exception e) {
                                warn.accept("Could not read history: " + e.getMessage());
                                return List.<ChatTurn>of();
                            }
                        },
                        executor)
                .exceptionally(e -> List.of());
    }

    /** Stores one finished pair. Failures are logged, they never break the reply. */
    public CompletableFuture<Void> record(UUID player, String name, String user, String assistant) {
        if (PromptBuilder.isBlank(user) || PromptBuilder.isBlank(assistant)) {
            // An empty part would make the next request invalid (fix-4).
            java.util.logging.Logger.getLogger("ClaudeChat")
                    .fine("Not storing a history pair with an empty part.");
            return CompletableFuture.completedFuture(null);
        }
        PluginConfig.Memory cfg = config.get();
        long now = System.currentTimeMillis();
        return CompletableFuture.runAsync(
                        () -> {
                            try {
                                storage.append(
                                        player,
                                        name,
                                        new ChatTurn(user, assistant),
                                        cfg.privatePairs(),
                                        cfg.retentionDays(),
                                        now);
                            } catch (Exception e) {
                                warn.accept("Could not store history: " + e.getMessage());
                            }
                        },
                        executor)
                .exceptionally(e -> null);
    }

    /**
     * Removes history pairs with an empty part once per database (fix-4). Runs on the SQLite
     * thread. Completes with the number of removed pairs, 0 on failure.
     */
    public CompletableFuture<Integer> cleanupEmptyPairs() {
        return call(
                "clean up the history",
                s -> {
                    int n = s.removeEmptyTurnsOnce();
                    if (n > 0) {
                        java.util.logging.Logger.getLogger("ClaudeChat")
                                .info("Removed " + n + " empty history pair(s) from history.db.");
                    }
                    return n;
                },
                0);
    }

    /** Money spent on a day, read on the SQLite thread. Completes with 0 when the DB fails. */
    public CompletableFuture<Double> dailyCost(String day) {
        return CompletableFuture.supplyAsync(
                        () -> {
                            try {
                                return storage.dailyCost(day);
                            } catch (Exception e) {
                                warn.accept("Could not read daily usage: " + e.getMessage());
                                return 0.0;
                            }
                        },
                        executor)
                .exceptionally(e -> 0.0);
    }

    /** Adds one request to the day's usage totals. Failures are logged only. */
    public CompletableFuture<Void> addDailyUsage(
            String day, brokoli5191.claudechat.model.UsageRecord usage, double costUsd) {
        try {
            return CompletableFuture.runAsync(
                            () -> {
                                try {
                                    storage.addDailyUsage(day, usage, costUsd);
                                } catch (Exception e) {
                                    warn.accept("Could not store daily usage: " + e.getMessage());
                                }
                            },
                            executor)
                    .exceptionally(e -> null);
        } catch (java.util.concurrent.RejectedExecutionException e) {
            // Closed already: the plugin shuts the chat service down first, so this is only a
            // very late straggler. Say so instead of throwing into the HTTP thread.
            warn.accept("Daily usage of " + day + " (" + costUsd + " USD) could not be stored: closed.");
            return CompletableFuture.completedFuture(null);
        }
    }

    /** Runs a storage call on the SQLite thread. Failures are logged and give the fallback. */
    private <T> CompletableFuture<T> call(String what, Sql<T> sql, T fallback) {
        return CompletableFuture.supplyAsync(
                        () -> {
                            try {
                                return sql.run(storage);
                            } catch (Exception e) {
                                warn.accept("Could not " + what + ": " + e.getMessage());
                                return fallback;
                            }
                        },
                        executor)
                .exceptionally(e -> fallback);
    }

    @FunctionalInterface
    private interface Sql<T> {
        T run(SQLiteStorage storage) throws Exception;
    }

    /** Loads the block list from the database into RAM. Call once at startup. */
    public CompletableFuture<Void> loadBlocked() {
        return call("read the block list", SQLiteStorage::loadBlocked, Map.<UUID, String>of())
                .thenAccept(
                        m -> {
                            blocked.clear();
                            blocked.putAll(m);
                        });
    }

    /** Key of the lock mode in the settings table. */
    static final String LOCK_KEY = "lock";

    private volatile LockMode lockMode = LockMode.OFF;

    /** Loads the persisted lock mode into RAM. Call once at startup, next to {@link #loadBlocked}. */
    public CompletableFuture<Void> loadLock() {
        return call("read the lock", s -> s.loadSetting(LOCK_KEY), (String) null)
                .thenAccept(v -> lockMode = LockMode.parse(v));
    }

    /** The current lock mode. Reads RAM only, safe on the main thread. */
    public LockMode lockMode() {
        return lockMode;
    }

    /** Sets the lock at once in RAM, persists asynchronously (survives restart and reload). */
    public CompletableFuture<Void> setLock(LockMode mode) {
        lockMode = mode;
        return call(
                "store the lock", s -> {
                    s.saveSetting(LOCK_KEY, mode.name());
                    return null;
                }, null);
    }

    /** Whether the player is blocked. Reads RAM only, safe on the main thread. */
    public boolean isBlocked(UUID player) {
        return blocked.containsKey(player);
    }

    /** Names of blocked players, for tab completion. */
    public List<String> blockedNames() {
        return List.copyOf(blocked.values());
    }

    /** Blocks at once in RAM, persists asynchronously. */
    public CompletableFuture<Void> block(UUID player, String name) {
        blocked.put(player, name);
        long now = System.currentTimeMillis();
        return call(
                "store the block", s -> {
                    s.block(player, name, now);
                    return null;
                }, null);
    }

    /** Unblocks at once in RAM, persists asynchronously. Completes with whether they were blocked. */
    public CompletableFuture<Boolean> unblock(UUID player) {
        boolean was = blocked.remove(player) != null;
        return call("remove the block", s -> s.unblock(player), false).thenApply(db -> was || db);
    }

    /** Deletes the private history of a player. Completes with the number of removed pairs. */
    public CompletableFuture<Integer> deleteHistory(UUID player) {
        return call("delete the history", s -> s.deleteHistory(player), 0);
    }

    /** A UUID for a name seen before, or null. */
    public CompletableFuture<UUID> findUuid(String name) {
        for (Map.Entry<UUID, String> e : blocked.entrySet()) {
            if (e.getValue().equalsIgnoreCase(name)) return CompletableFuture.completedFuture(e.getKey());
        }
        return call("look up a player", s -> s.findUuidByName(name), null);
    }

    /** Writes one request-log row (spec 9). */
    public CompletableFuture<Void> logRequest(
            UUID player,
            String name,
            String channel,
            String mode,
            String request,
            String outcome,
            brokoli5191.claudechat.model.UsageRecord usage,
            double costUsd,
            int retentionDays) {
        long now = System.currentTimeMillis();
        return call(
                "write the request log", s -> {
                    s.logRequest(
                            now, player, name, channel, mode, request, outcome, usage, costUsd, retentionDays);
                    return null;
                }, null);
    }

    public CompletableFuture<SQLiteStorage.Totals> totalsSince(UUID player, long sinceMillis) {
        return call(
                "read usage",
                s -> s.totalsSince(player, sinceMillis),
                new SQLiteStorage.Totals(0, 0, 0, 0, 0, 0, 0));
    }

    public CompletableFuture<List<SQLiteStorage.PlayerTotals>> totalsByPlayer(
            long todayStartMillis, long sinceMillis) {
        return call(
                "read usage",
                s -> s.totalsByPlayer(todayStartMillis, sinceMillis),
                List.<SQLiteStorage.PlayerTotals>of());
    }

    /** Database size in bytes (file system only). */
    public CompletableFuture<Long> dbSizeBytes() {
        return call("read the database size", s -> s.sizeBytes(), -1L);
    }

    /** Waits up to 5 seconds for pending writes, then closes the database. */
    @Override
    public void close() {
        close(java.time.Duration.ofSeconds(5));
    }

    /** Waits up to {@code wait} for pending writes (they are cancelled after that), then closes. */
    public void close(java.time.Duration wait) {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(Math.max(0L, wait.toNanos()), TimeUnit.NANOSECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
        try {
            storage.close();
        } catch (Exception e) {
            warn.accept("Could not close the history database: " + e.getMessage());
        }
    }
}
