package brokoli5191.claudechat.service;

import brokoli5191.claudechat.mood.Mode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * In-memory counters for {@code /claudechat mood} and {@code /claudechat debug}: mode counts and
 * role breaks of the current day, the last errors and recent API latencies. Thread-safe.
 */
public final class DiagnosticsService {

    static final int KEEP_ERRORS = 5;
    static final int KEEP_LATENCIES = 20;

    private final Clock clock;
    private final Supplier<ZoneId> zone;

    private LocalDate day;
    private final Map<Mode, Integer> modes = new EnumMap<>(Mode.class);
    private int roleBreaks;
    private int skips;
    private final Deque<String> errors = new ArrayDeque<>();
    private final Deque<Long> latencies = new ArrayDeque<>();

    public DiagnosticsService(Clock clock, Supplier<ZoneId> zone) {
        this.clock = clock;
        this.zone = zone;
    }

    public synchronized void mode(Mode mode) {
        rollover();
        modes.merge(mode, 1, Integer::sum);
    }

    /** A CONTINUE request that the model answered with {@code <<skip>>}. */
    public synchronized void skip() {
        rollover();
        skips++;
    }

    public synchronized void roleBreak() {
        rollover();
        roleBreaks++;
    }

    public synchronized void error(String text) {
        errors.addLast(clock.instant() + " " + text);
        while (errors.size() > KEEP_ERRORS) errors.removeFirst();
    }

    public synchronized void latency(long millis) {
        latencies.addLast(millis);
        while (latencies.size() > KEEP_LATENCIES) latencies.removeFirst();
    }

    /** Mode counts today, every mode present (zero when unused). */
    public synchronized Map<Mode, Integer> modesToday() {
        rollover();
        Map<Mode, Integer> out = new EnumMap<>(Mode.class);
        for (Mode m : Mode.values()) out.put(m, modes.getOrDefault(m, 0));
        return out;
    }

    public synchronized int skipsToday() {
        rollover();
        return skips;
    }

    public synchronized int roleBreaksToday() {
        rollover();
        return roleBreaks;
    }

    /** Newest first. */
    public synchronized List<String> lastErrors() {
        List<String> out = new ArrayList<>(errors);
        java.util.Collections.reverse(out);
        return out;
    }

    /** Recent latencies in millis, oldest first. */
    public synchronized List<Long> latencies() {
        return new ArrayList<>(latencies);
    }

    private void rollover() {
        LocalDate now = LocalDate.ofInstant(clock.instant(), zone.get());
        if (!now.equals(day)) {
            day = now;
            modes.clear();
            roleBreaks = 0;
            skips = 0;
        }
    }
}
