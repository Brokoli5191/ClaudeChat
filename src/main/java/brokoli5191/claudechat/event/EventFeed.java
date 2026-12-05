package brokoli5191.claudechat.event;

import brokoli5191.claudechat.config.PluginConfig;
import java.time.Clock;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.Supplier;

/** Volatile ring buffer of recent server events (spec 6.3). Thread-safe. */
public final class EventFeed {

    public static final ZoneId ZONE = ZoneId.of("Europe/Vienna");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

    private record Entry(long at, String line) {}

    private final Supplier<PluginConfig.Events> config;
    private final Clock clock;
    private final Deque<Entry> entries = new ArrayDeque<>();

    public EventFeed(Supplier<PluginConfig.Events> config, Clock clock) {
        this.config = config;
        this.clock = clock;
    }

    /** Adds one event, stored as {@code HH:mm text}. Blank text is ignored. */
    public void add(String text) {
        if (text == null || text.isBlank()) return;
        long now = clock.millis();
        String time = TIME.format(clock.instant().atZone(ZONE));
        String line = time + " " + text.replace('\n', ' ').strip();
        synchronized (entries) {
            entries.addLast(new Entry(now, line));
            prune();
        }
    }

    /** Events that are still fresh, oldest first. */
    public List<String> snapshot() {
        synchronized (entries) {
            prune();
            List<String> out = new ArrayList<>(entries.size());
            entries.forEach(e -> out.add(e.line()));
            return out;
        }
    }

    private void prune() {
        PluginConfig.Events cfg = config.get();
        long oldest = clock.millis() - cfg.maxAgeMinutes() * 60_000L;
        while (!entries.isEmpty() && entries.peekFirst().at() < oldest) entries.removeFirst();
        while (entries.size() > Math.max(cfg.lines(), 0)) entries.removeFirst();
    }
}
