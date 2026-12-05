package brokoli5191.claudechat.mood;

import brokoli5191.claudechat.config.PluginConfig;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.random.RandomGenerator;

/**
 * Decides the mode of each request before the API is asked (spec 3). State lives in RAM only.
 */
public final class MoodService {

    /**
     * The outcome of one decision. {@code attempt} and {@code originalQuestion} are set for PLEAD
     * and FORCED_YIELD, {@code alias} for REDIRECT.
     */
    public record Decision(Mode mode, int attempt, String originalQuestion, String alias) {
        static Decision of(Mode mode) {
            return new Decision(mode, 0, null, null);
        }
    }

    private record Sulk(String originalQuestion, long since, int attempts) {}

    private final Supplier<PluginConfig.Mood> mood;
    private final Supplier<PluginConfig.Redirect> redirect;
    private final Supplier<? extends Collection<String>> onlineNames;
    private final RandomGenerator random;
    private final Clock clock;

    private final Map<UUID, Sulk> sulking = new ConcurrentHashMap<>();
    private final Map<UUID, Boolean> redirected = new ConcurrentHashMap<>();
    /** Millis at which the last sulk ended, per player. */
    private final Map<UUID, Long> sulkEnded = new ConcurrentHashMap<>();

    public MoodService(
            Supplier<PluginConfig.Mood> mood,
            Supplier<PluginConfig.Redirect> redirect,
            Supplier<? extends Collection<String>> onlineNames,
            RandomGenerator random,
            Clock clock) {
        this.mood = mood;
        this.redirect = redirect;
        this.onlineNames = onlineNames;
        this.random = random;
        this.clock = clock;
    }

    /** Picks the mode for one request and updates the state. */
    public synchronized Decision decide(UUID player, String playerName, String text) {
        PluginConfig.Mood cfg = mood.get();
        if (!cfg.enabled()) return Decision.of(Mode.ANSWER);
        long now = clock.millis();

        // 1. A sulking player pleads.
        Sulk sulk = sulking.get(player);
        if (sulk != null && now - sulk.since() >= cfg.sulkTimeoutMinutes() * 60_000L) {
            // Expired: silent end, the cooldown counts from the moment the timeout was reached.
            sulking.remove(player);
            sulkEnded.put(player, sulk.since() + cfg.sulkTimeoutMinutes() * 60_000L);
            sulk = null;
        }
        if (sulk != null) {
            int attempts = sulk.attempts() + 1;
            if (attempts >= cfg.forceYieldAfter()) {
                endSulk(player, now);
                return new Decision(Mode.FORCED_YIELD, attempts, sulk.originalQuestion(), null);
            }
            sulking.put(player, new Sulk(sulk.originalQuestion(), sulk.since(), attempts));
            return new Decision(Mode.PLEAD, attempts, sulk.originalQuestion(), null);
        }

        // 2. Redirected earlier: the next request is always answered.
        if (redirected.remove(player) != null) return Decision.of(Mode.ANSWER);

        // 3. Roll. The bands are cumulative; a band that is not possible turns into ANSWER.
        double refuseEnd = cfg.refuseChance();
        PluginConfig.Redirect rd = redirect.get();
        double redirectEnd = refuseEnd + rd.chance();
        double derailEnd = redirectEnd + cfg.derailChance();
        double r = random.nextDouble();
        if (r < refuseEnd) {
            if (!refuseBlocked(player, now, cfg)) {
                sulking.put(player, new Sulk(text, now, 0));
                return Decision.of(Mode.REFUSE);
            }
            return Decision.of(Mode.ANSWER);
        }
        if (r < redirectEnd) {
            PluginConfig.RedirectTarget target = pickTarget(rd, playerName);
            if (target == null) return Decision.of(Mode.ANSWER);
            redirected.put(player, Boolean.TRUE);
            return new Decision(Mode.REDIRECT, 0, null, pickAlias(target));
        }
        if (r < derailEnd) return Decision.of(Mode.DERAIL);
        return Decision.of(Mode.ANSWER);
    }

    /** Opaque copy of one player's mood state, see {@link #checkpoint}. */
    public static final class Checkpoint {
        private final Sulk sulk;
        private final Boolean redirected;
        private final Long sulkEnded;

        private Checkpoint(Sulk sulk, Boolean redirected, Long sulkEnded) {
            this.sulk = sulk;
            this.redirected = redirected;
            this.sulkEnded = sulkEnded;
        }
    }

    /**
     * Copies the state of one player. Take it before {@link #decide} so that a request that is then
     * turned away (for example because the server is at capacity) can be undone with
     * {@link #restore}: a plead attempt that never reached the model must not count.
     */
    public synchronized Checkpoint checkpoint(UUID player) {
        return new Checkpoint(
                sulking.get(player), redirected.get(player), sulkEnded.get(player));
    }

    /** Puts the state of the player back to what {@link #checkpoint} copied. */
    public synchronized void restore(UUID player, Checkpoint saved) {
        put(sulking, player, saved.sulk);
        put(redirected, player, saved.redirected);
        put(sulkEnded, player, saved.sulkEnded);
    }

    private static <T> void put(Map<UUID, T> map, UUID key, T value) {
        if (value == null) map.remove(key);
        else map.put(key, value);
    }

    /** The model gave in during PLEAD (reply began with {@code <<yield>>}). */
    public synchronized void yielded(UUID player) {
        if (sulking.remove(player) != null) sulkEnded.put(player, clock.millis());
    }

    /** {@code /claudechat reset <player>}: forgets all mood state of a player. */
    public synchronized void reset(UUID player) {
        sulking.remove(player);
        redirected.remove(player);
        sulkEnded.remove(player);
    }

    /** Forgets all mood state. */
    public synchronized void resetAll() {
        sulking.clear();
        redirected.clear();
        sulkEnded.clear();
    }

    /** One player's mood state for {@code /claudechat mood}. */
    public record PlayerState(
            UUID player,
            boolean sulking,
            int sulkAttempts,
            long sulkMinutes,
            boolean redirected,
            long refuseCooldownMinutesLeft) {}

    /** Snapshot of everyone with a sulk, a pending redirect or a running refuse cooldown. */
    public synchronized List<PlayerState> snapshot() {
        PluginConfig.Mood cfg = mood.get();
        long now = clock.millis();
        java.util.Set<UUID> ids = new java.util.LinkedHashSet<>();
        ids.addAll(sulking.keySet());
        ids.addAll(redirected.keySet());
        ids.addAll(sulkEnded.keySet());
        List<PlayerState> out = new ArrayList<>();
        for (UUID id : ids) {
            Sulk s = sulking.get(id);
            Long ended = sulkEnded.get(id);
            long left = 0;
            if (ended != null) {
                long remaining = cfg.refuseCooldownMinutes() * 60_000L - (now - ended);
                if (remaining > 0) left = (remaining + 59_999) / 60_000;
            }
            if (s == null && !redirected.containsKey(id) && left == 0) continue;
            out.add(
                    new PlayerState(
                            id,
                            s != null,
                            s == null ? 0 : s.attempts(),
                            s == null ? 0 : Math.max(0, (now - s.since()) / 60_000L),
                            redirected.containsKey(id),
                            left));
        }
        return out;
    }

    private void endSulk(UUID player, long now) {
        sulking.remove(player);
        sulkEnded.put(player, now);
    }

    private boolean refuseBlocked(UUID player, long now, PluginConfig.Mood cfg) {
        Long ended = sulkEnded.get(player);
        return ended != null && now - ended < cfg.refuseCooldownMinutes() * 60_000L;
    }

    /** A target that is online and is not the asker, or null. */
    private PluginConfig.RedirectTarget pickTarget(PluginConfig.Redirect rd, String asker) {
        Collection<String> online = onlineNames.get();
        List<PluginConfig.RedirectTarget> available = new ArrayList<>();
        for (PluginConfig.RedirectTarget t : rd.targets()) {
            if (t.player().equalsIgnoreCase(asker)) continue;
            if (online.stream().anyMatch(n -> n.equalsIgnoreCase(t.player()))) available.add(t);
        }
        if (available.isEmpty()) return null;
        return available.get(random.nextInt(available.size()));
    }

    /** A nickname of the target, weighted by the configured aliases. */
    private String pickAlias(PluginConfig.RedirectTarget target) {
        double total = 0;
        for (double w : target.aliases().values()) total += Math.max(w, 0);
        if (total <= 0) return target.player();
        double r = random.nextDouble() * total;
        String last = target.player();
        for (Map.Entry<String, Double> e : target.aliases().entrySet()) {
            double w = Math.max(e.getValue(), 0);
            if (w <= 0) continue;
            last = e.getKey();
            if (r < w) return e.getKey();
            r -= w;
        }
        return last;
    }
}
