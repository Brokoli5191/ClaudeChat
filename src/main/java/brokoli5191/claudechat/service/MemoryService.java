package brokoli5191.claudechat.service;

import brokoli5191.claudechat.config.PluginConfig;
import brokoli5191.claudechat.model.ChatTurn;
import brokoli5191.claudechat.storage.SQLiteStorage;
import java.util.List;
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
    }

    /** Waits up to 5 seconds for pending writes, then closes the database. */
    @Override
    public void close() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) executor.shutdownNow();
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
