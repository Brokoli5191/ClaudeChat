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

    /** The outcome of one decision. {@code alias} is set for REDIRECT. */
    public record Decision(Mode mode, String alias) {
        static Decision of(Mode mode) {
            return new Decision(mode, null);
        }
    }

    /** What the next request of a player is guaranteed to be: answered, without rolling. */
    public enum Flag {
        REFUSED,
        REDIRECTED
    }

    private final Supplier<PluginConfig.Mood> mood;
    private final Supplier<PluginConfig.Redirect> redirect;
    private final Supplier<? extends Collection<String>> onlineNames;
    private final RandomGenerator random;
    private final Clock clock;

    /** Set after REFUSE or REDIRECT. Never expires, cleared by the next model reply or a reset. */
    private final Map<UUID, Flag> flags = new ConcurrentHashMap<>();
    /** Millis of the last REFUSE per player. */
    private final Map<UUID, Long> lastRefuse = new ConcurrentHashMap<>();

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

    /** Picks the mode for one triggered or private request and updates the state. */
    public synchronized Decision decide(UUID player, String playerName, String text) {
        PluginConfig.Mood cfg = mood.get();
        if (!cfg.enabled()) return Decision.of(Mode.ANSWER);
        long now = clock.millis();

        // 1. Refused or redirected earlier: the next request is always answered, without rolling.
        if (flags.remove(player) != null) return Decision.of(Mode.ANSWER);

        // 2. Roll. The bands are cumulative; a band that is not possible turns into ANSWER.
        double refuseEnd = cfg.refuseChance();
        PluginConfig.Redirect rd = redirect.get();
        double redirectEnd = refuseEnd + rd.chance();
        double derailEnd = redirectEnd + cfg.derailChance();
        double r = random.nextDouble();
        if (r < refuseEnd) {
            if (refuseBlocked(player, now, cfg)) return Decision.of(Mode.ANSWER);
            flags.put(player, Flag.REFUSED);
            lastRefuse.put(player, now);
            return Decision.of(Mode.REFUSE);
        }
        if (r < redirectEnd) {
            PluginConfig.RedirectTarget target = pickTarget(rd, playerName);
            if (target == null) return Decision.of(Mode.ANSWER);
            flags.put(player, Flag.REDIRECTED);
            return new Decision(Mode.REDIRECT, pickAlias(target));
        }
        if (r < derailEnd) return Decision.of(Mode.DERAIL);
        return Decision.of(Mode.ANSWER);
    }

    /**
     * A model reply was sent to a CONTINUE message: the pending flag, if any, is used up. A skipped
     * CONTINUE does not call this.
     */
    public synchronized void consumeFlag(UUID player) {
        flags.remove(player);
    }

    /** Opaque copy of one player's mood state, see {@link #checkpoint}. */
    public static final class Checkpoint {
        private final Flag flag;
        private final Long lastRefuse;

        private Checkpoint(Flag flag, Long lastRefuse) {
            this.flag = flag;
            this.lastRefuse = lastRefuse;
        }
    }

    /**
     * Copies the state of one player. Take it before {@link #decide} so that a request that is then
     * turned away (for example because the server is at capacity) can be undone with
     * {@link #restore}: the "answered after redirect" flag must not be used up by it.
     */
    public synchronized Checkpoint checkpoint(UUID player) {
        return new Checkpoint(flags.get(player), lastRefuse.get(player));
    }

    /** Puts the state of the player back to what {@link #checkpoint} copied. */
    public synchronized void restore(UUID player, Checkpoint saved) {
        put(flags, player, saved.flag);
        put(lastRefuse, player, saved.lastRefuse);
    }

    private static <T> void put(Map<UUID, T> map, UUID key, T value) {
        if (value == null) map.remove(key);
        else map.put(key, value);
    }

    /** {@code /claudechat reset}: forgets all mood state of a player. */
    public synchronized void reset(UUID player) {
        flags.remove(player);
        lastRefuse.remove(player);
    }

    /** Forgets all mood state. */
    public synchronized void resetAll() {
        flags.clear();
        lastRefuse.clear();
    }

    /** One player's mood state for {@code /claudechat mood}. {@code flag} may be null. */
    public record PlayerState(UUID player, Flag flag, long refuseCooldownMinutesLeft) {}

    /** Snapshot of everyone with a pending flag or a running refuse cooldown. */
    public synchronized List<PlayerState> snapshot() {
        PluginConfig.Mood cfg = mood.get();
        long now = clock.millis();
        java.util.Set<UUID> ids = new java.util.LinkedHashSet<>();
        ids.addAll(flags.keySet());
        ids.addAll(lastRefuse.keySet());
        List<PlayerState> out = new ArrayList<>();
        for (UUID id : ids) {
            Flag flag = flags.get(id);
            Long last = lastRefuse.get(id);
            long left = 0;
            if (last != null) {
                long remaining = cfg.refuseCooldownMinutes() * 60_000L - (now - last);
                if (remaining > 0) left = (remaining + 59_999) / 60_000;
            }
            if (flag == null && left == 0) continue;
            out.add(new PlayerState(id, flag, left));
        }
        return out;
    }

    private boolean refuseBlocked(UUID player, long now, PluginConfig.Mood cfg) {
        Long last = lastRefuse.get(player);
        return last != null && now - last < cfg.refuseCooldownMinutes() * 60_000L;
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
