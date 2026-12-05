package brokoli5191.claudechat.service;

import brokoli5191.claudechat.config.PluginConfig;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.Supplier;

/** Volatile ring buffer of recent public chat lines (spec 6.2). Thread-safe. */
public final class ChannelContext {

    private record Entry(long at, String line) {}

    private final Supplier<PluginConfig.PublicContext> config;
    private final Clock clock;
    private final Deque<Entry> entries = new ArrayDeque<>();

    public ChannelContext(Supplier<PluginConfig.PublicContext> config, Clock clock) {
        this.config = config;
        this.clock = clock;
    }

    /** Adds one line, formatted like {@code <Max> text}. */
    public void add(String sender, String text) {
        String line = "<" + sender + "> " + text.replace('\n', ' ').strip();
        synchronized (entries) {
            entries.addLast(new Entry(clock.millis(), line));
            prune();
        }
    }

    /** Lines that are still fresh, oldest first. */
    public List<String> snapshot() {
        synchronized (entries) {
            prune();
            List<String> out = new ArrayList<>(entries.size());
            entries.forEach(e -> out.add(e.line()));
            return out;
        }
    }

    private void prune() {
        PluginConfig.PublicContext cfg = config.get();
        long oldest = clock.millis() - cfg.maxAgeMinutes() * 60_000L;
        while (!entries.isEmpty() && entries.peekFirst().at() < oldest) entries.removeFirst();
        while (entries.size() > Math.max(cfg.lines(), 0)) entries.removeFirst();
    }
}
