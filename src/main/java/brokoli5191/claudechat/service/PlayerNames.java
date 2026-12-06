package brokoli5191.claudechat.service;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/**
 * Player names for output (spec 8: never I/O on the main thread). Online players are looked up
 * directly on the calling (main) thread. Everybody else is resolved on the async executor from the
 * server's profile cache, so the main thread never touches the player data files.
 */
public final class PlayerNames {

    /** Where names come from. Kept small so that tests can fake it. */
    public interface Source {
        /** Name of an online player, or null. Cheap, main thread. */
        String online(UUID id);

        /** Name from the server's player cache, or null. May block, never call on the main thread. */
        String cached(UUID id);
    }

    private final Source source;
    private final Executor async;

    public PlayerNames(Source source, Executor async) {
        this.source = source;
        this.async = async;
    }

    /** The name, or the UUID as text when it is unknown. Never null. */
    public CompletableFuture<String> name(UUID id) {
        String online = source.online(id);
        if (online != null) return CompletableFuture.completedFuture(online);
        return CompletableFuture.supplyAsync(
                () -> {
                    String cached = source.cached(id);
                    return cached != null ? cached : id.toString();
                },
                async);
    }

    /** Names in the same order as the ids. */
    public CompletableFuture<List<String>> names(List<UUID> ids) {
        List<CompletableFuture<String>> parts = new ArrayList<>();
        for (UUID id : ids) parts.add(name(id));
        return CompletableFuture.allOf(parts.toArray(CompletableFuture[]::new))
                .thenApply(v -> parts.stream().map(CompletableFuture::join).toList());
    }
}
