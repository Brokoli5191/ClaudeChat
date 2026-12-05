package brokoli5191.claudechat.service;

import brokoli5191.claudechat.config.PluginConfig;
import java.time.Clock;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;

/**
 * Per-player cooldown, one in-flight request per player and the global concurrency limit (spec 8).
 * Thread-safe. The budget lives in {@link UsageService}.
 */
public final class LimitService {

    private static final int CLEANUP_THRESHOLD = 256;

    private final Supplier<PluginConfig.Limits> limits;
    private final Clock clock;
    private final Map<UUID, Long> lastRequest = new ConcurrentHashMap<>();
    private final Set<UUID> inFlight = ConcurrentHashMap.newKeySet();
    private final ShrinkableSemaphore global = new ShrinkableSemaphore();
    private int permitsConfigured;

    /** Semaphore that can give permits back to the pool of "unavailable" ones (reload). */
    private static final class ShrinkableSemaphore extends Semaphore {
        ShrinkableSemaphore() {
            super(0);
        }

        void shrink(int n) {
            reducePermits(n);
        }
    }
    private boolean permitsInitialised;

    public LimitService(Supplier<PluginConfig.Limits> limits, Clock clock) {
        this.limits = limits;
        this.clock = clock;
    }

    /**
     * Starts the cooldown for the player. Returns 0 when the request may go ahead (the cooldown
     * has then been restarted), otherwise the remaining whole seconds, rounded up. With
     * {@code bypass} the cooldown is never applied.
     */
    public int cooldown(UUID player, boolean bypass) {
        long now = clock.millis();
        if (bypass) return 0;
        long windowMs = limits.get().cooldownSeconds() * 1000L;
        if (windowMs <= 0) return 0;
        int[] remaining = {0};
        lastRequest.compute(
                player,
                (id, last) -> {
                    if (last != null && now - last < windowMs) {
                        remaining[0] = (int) Math.ceil((windowMs - (now - last)) / 1000.0);
                        return last;
                    }
                    return now;
                });
        if (lastRequest.size() > CLEANUP_THRESHOLD) {
            lastRequest.values().removeIf(t -> now - t >= windowMs);
        }
        return remaining[0];
    }

    /** True when the player had no request in flight. Pair with {@link #endRequest}. */
    public boolean beginRequest(UUID player) {
        return inFlight.add(player);
    }

    public void endRequest(UUID player) {
        inFlight.remove(player);
    }

    public boolean inFlight(UUID player) {
        return inFlight.contains(player);
    }

    /** Takes a global permit without waiting. False means everything is busy. */
    public boolean tryAcquireGlobal() {
        syncPermits();
        return global.tryAcquire();
    }

    public void releaseGlobal() {
        global.release();
    }

    public int availableGlobal() {
        syncPermits();
        return global.availablePermits();
    }

    /** Applies a changed {@code limits.max-concurrent} after a reload without losing accounting. */
    private synchronized void syncPermits() {
        int wanted = Math.max(limits.get().maxConcurrent(), 1);
        if (!permitsInitialised) {
            global.release(wanted);
            permitsInitialised = true;
        } else if (wanted > permitsConfigured) {
            global.release(wanted - permitsConfigured);
        } else if (wanted < permitsConfigured) {
            global.shrink(permitsConfigured - wanted);
        }
        permitsConfigured = wanted;
    }

    /** Players currently holding an in-flight slot, for diagnostics. */
    public Set<UUID> inFlightPlayers() {
        return new HashSet<>(inFlight);
    }
}
