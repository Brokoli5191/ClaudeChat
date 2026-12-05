package brokoli5191.claudechat.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import brokoli5191.claudechat.TestClock;
import brokoli5191.claudechat.config.PluginConfig;
import brokoli5191.claudechat.model.UsageRecord;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class UsageServiceTest {

    private static final PluginConfig.Pricing HAIKU =
            new PluginConfig.Pricing(0.10, 0.50, 0.01, 0.125, 10.0);

    private final List<String> warnings = new ArrayList<>();
    private final List<String> stored = new ArrayList<>();

    private UsageService service(TestClock clock, PluginConfig.Pricing pricing, double budget) {
        return new UsageService(
                () -> new PluginConfig.Limits(5, 3, budget, "Europe/Vienna"),
                () -> pricing,
                clock,
                warnings::add,
                (day, u, c) -> stored.add(day + ":" + c));
    }

    @Test
    void costUsesAllFivePrices() {
        UsageRecord u = new UsageRecord(1_000_000, 2_000_000, 10_000_000, 4_000_000, 3);
        // 0.10 + 1.00 + 0.10 + 0.50 + 0.03
        assertEquals(1.73, UsageService.cost(u, HAIKU), 1e-9);
    }

    @Test
    void costIsNullWithMissingPrice() {
        var p = new PluginConfig.Pricing(0.10, 0.50, null, 0.125, 10.0);
        assertNull(UsageService.cost(UsageRecord.EMPTY, p));
    }

    @Test
    void blocksOnceTheBudgetIsReached() {
        TestClock clock = new TestClock(Instant.parse("2026-12-05T12:00:00Z"));
        UsageService s = service(clock, HAIKU, 1.0);
        assertFalse(s.blocked());
        s.record(new UsageRecord(0, 1_000_000, 0, 0, 0)); // 0.50
        assertFalse(s.blocked());
        s.record(new UsageRecord(0, 1_000_000, 0, 0, 0)); // 1.00 total
        assertTrue(s.blocked());
        assertEquals(List.of("2026-12-05:0.5", "2026-12-05:0.5"), stored);
    }

    @Test
    void resetsAtMidnightInVienna() {
        // 22:30 UTC is 23:30 in Vienna (winter), 23:30 UTC is already the next day there.
        TestClock clock = new TestClock(Instant.parse("2026-12-05T22:30:00Z"));
        UsageService s = service(clock, HAIKU, 0.4);
        s.record(new UsageRecord(0, 1_000_000, 0, 0, 0));
        assertTrue(s.blocked());
        assertEquals("2026-12-05", s.today());
        assertTrue(s.claimAdminNotice());
        assertFalse(s.claimAdminNotice());

        clock.now = Instant.parse("2026-12-05T23:00:00Z");
        assertEquals("2026-12-06", s.today());
        assertFalse(s.blocked());
        assertEquals(0.0, s.spentToday());
        assertTrue(s.claimAdminNotice());
    }

    @Test
    void summerTimeShiftsTheBoundary() {
        // 22:30 UTC in July is 00:30 CEST of the next day.
        TestClock clock = new TestClock(Instant.parse("2026-07-10T21:59:00Z"));
        UsageService s = service(clock, HAIKU, 1.0);
        assertEquals("2026-07-10", s.today());
        clock.now = Instant.parse("2026-07-10T22:00:00Z");
        assertEquals("2026-07-11", s.today());
    }

    @Test
    void incompletePricingFailsClosedAndWarnsOnce() {
        TestClock clock = new TestClock(Instant.parse("2026-12-05T12:00:00Z"));
        var broken = new PluginConfig.Pricing(null, null, null, null, null);
        UsageService s = service(clock, broken, 100.0);
        assertTrue(s.blocked());
        assertTrue(s.blocked());
        s.record(new UsageRecord(5, 5, 0, 0, 0));
        assertEquals(1, warnings.size());
        assertEquals(0.0, s.spentToday());
    }

    @Test
    void seedAddsEarlierSpendOfTheSameDayOnly() {
        TestClock clock = new TestClock(Instant.parse("2026-12-05T12:00:00Z"));
        UsageService s = service(clock, HAIKU, 3.0);
        s.seed("2026-12-04", 2.9);
        assertFalse(s.blocked());
        s.seed("2026-12-05", 3.0);
        assertTrue(s.blocked());
    }

    @Test
    void invalidTimezoneFallsBackToVienna() {
        TestClock clock = new TestClock(Instant.parse("2026-12-05T23:30:00Z"));
        UsageService s =
                new UsageService(
                        () -> new PluginConfig.Limits(5, 3, 3.0, "Mars/Olympus"),
                        () -> HAIKU,
                        clock,
                        warnings::add,
                        (d, u, c) -> {});
        assertEquals("2026-12-06", s.today());
        assertEquals(1, warnings.size());
    }
}
