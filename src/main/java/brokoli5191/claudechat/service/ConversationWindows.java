package brokoli5191.claudechat.service;

import brokoli5191.claudechat.config.PluginConfig;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Per-player conversation windows of the public channel (spec 3.5). After Claude replied publicly
 * to a player, that player's untriggered messages count as requests (mode CONTINUE) for
 * {@code window-seconds}, counted from the moment the last line of the reply was sent. Thread-safe:
 * {@link #isOpen} is a lock-free map lookup and may be called on the async chat thread.
 */
public final class ConversationWindows {

    private static final int PRUNE_THRESHOLD = 64;

    /** This many skips in a row end the conversation. */
    static final int MAX_CONSECUTIVE_SKIPS = 2;

    /** Immutable, replaced as a whole. */
    private record Window(long expiresAtMillis, int turns, int skips) {}

    /** One open window for {@code /claudechat mood} and {@code /claudechat debug}. */
    public record State(UUID player, int turns, int maxTurns, long secondsLeft) {}

    private final Supplier<PluginConfig.Conversation> config;
    private final Clock clock;
    private final Map<UUID, Window> windows = new ConcurrentHashMap<>();

    public ConversationWindows(Supplier<PluginConfig.Conversation> config, Clock clock) {
        this.config = config;
        this.clock = clock;
    }

    private boolean enabled(PluginConfig.Conversation c) {
        return c.windowSeconds() > 0 && c.maxTurns() > 0;
    }

    /** True while the player's window has neither timed out nor used up its turns. Cheap. */
    public boolean isOpen(UUID player) {
        PluginConfig.Conversation c = config.get();
        Window w = windows.get(player);
        return w != null
                && enabled(c)
                && w.turns() < c.maxTurns()
                && clock.millis() < w.expiresAtMillis();
    }

    /**
     * A public reply to a triggered message was sent: a fresh window with the turn counter at 0,
     * measured from now.
     */
    public void open(UUID player) {
        PluginConfig.Conversation c = config.get();
        if (!enabled(c)) return;
        long now = clock.millis();
        windows.put(player, new Window(now + c.windowSeconds() * 1000L, 0, 0));
        if (windows.size() > PRUNE_THRESHOLD) {
            windows.values().removeIf(w -> now >= w.expiresAtMillis());
        }
    }

    /**
     * Counts one CONTINUE message against the window. False (and nothing counted) when the window
     * is not open any more.
     */
    public boolean beginContinue(UUID player) {
        if (!isOpen(player)) return false;
        windows.computeIfPresent(player, (id, w) -> new Window(w.expiresAtMillis(), w.turns() + 1, w.skips()));
        return true;
    }

    /**
     * A CONTINUE message got its reply: the window runs another {@code window-seconds}, unless the
     * turns are used up. Does nothing for a window that was closed meanwhile.
     */
    public void extend(UUID player) {
        PluginConfig.Conversation c = config.get();
        if (!enabled(c)) {
            windows.remove(player);
            return;
        }
        long now = clock.millis();
        windows.computeIfPresent(
                player,
                (id, w) ->
                        w.turns() >= c.maxTurns()
                                ? null
                                : new Window(now + c.windowSeconds() * 1000L, w.turns(), 0));
    }

    /**
     * A CONTINUE message was answered with {@code <<skip>>}: the deadline stays as it is and the
     * turn stays counted (by {@link #beginContinue}). The second skip in a row closes the window;
     * {@link #extend} (a real reply) resets the count.
     */
    public void skip(UUID player) {
        windows.computeIfPresent(
                player,
                (id, w) ->
                        w.skips() + 1 >= MAX_CONSECUTIVE_SKIPS
                                ? null
                                : new Window(w.expiresAtMillis(), w.turns(), w.skips() + 1));
    }

    public void close(UUID player) {
        windows.remove(player);
    }

    public void clear() {
        windows.clear();
    }

    /** All windows that are open right now. */
    public List<State> snapshot() {
        PluginConfig.Conversation c = config.get();
        long now = clock.millis();
        List<State> out = new ArrayList<>();
        for (Map.Entry<UUID, Window> e : windows.entrySet()) {
            Window w = e.getValue();
            if (!enabled(c) || w.turns() >= c.maxTurns() || now >= w.expiresAtMillis()) continue;
            out.add(new State(e.getKey(), w.turns(), c.maxTurns(), (w.expiresAtMillis() - now + 999) / 1000));
        }
        return out;
    }
}
