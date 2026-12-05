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
     * Remaining cooldown in whole seconds (rounded up), 0 when the player may ask. Only looks,
     * the cooldown is started with {@link #startCooldown} once a request has been accepted.
     * With {@code bypass} the cooldown never applies.
     */
    public int cooldownRemaining(UUID player, boolean bypass) {
        if (bypass) return 0;
        long windowMs = limits.get().cooldownSeconds() * 1000L;
        if (windowMs <= 0) return 0;
        Long last = lastRequest.get(player);
        if (last == null) return 0;
        long elapsed = clock.millis() - last;
        if (elapsed >= windowMs) return 0;
        return (int) Math.ceil((windowMs - elapsed) / 1000.0);
    }

    /**
     * Starts the cooldown. Call only for accepted requests: a rejection because of budget, load,
     * block or an unfinished previous answer must not cost the player a cooldown. No-op with
     * {@code bypass}.
     */
    public void startCooldown(UUID player, boolean bypass) {
        if (bypass) return;
        long now = clock.millis();
        long windowMs = limits.get().cooldownSeconds() * 1000L;
        if (windowMs <= 0) return;
        lastRequest.put(player, now);
        if (lastRequest.size() > CLEANUP_THRESHOLD) {
            lastRequest.values().removeIf(t -> now - t >= windowMs);
        }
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
