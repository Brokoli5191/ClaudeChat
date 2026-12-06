package brokoli5191.claudechat.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import brokoli5191.claudechat.TestClock;
import brokoli5191.claudechat.mood.Mode;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.Test;

class DiagnosticsServiceTest {

    private final TestClock clock = new TestClock(Instant.parse("2026-12-05T12:00:00Z"));
    private final DiagnosticsService d =
            new DiagnosticsService(clock, () -> ZoneId.of("Europe/Vienna"));

    @Test
    void countersResetAtMidnightInTheBudgetZone() {
        d.mode(Mode.ANSWER);
        d.mode(Mode.ANSWER);
        d.mode(Mode.REFUSE);
        d.roleBreak();
        d.mode(Mode.CONTINUE);
        d.skip();
        assertEquals(1, d.modesToday().get(Mode.CONTINUE));
        assertEquals(1, d.skipsToday());
        assertEquals(2, d.modesToday().get(Mode.ANSWER));
        assertEquals(0, d.modesToday().get(Mode.DERAIL));
        assertEquals(1, d.roleBreaksToday());
        // 23:30 UTC is already the next day in Vienna.
        clock.now = Instant.parse("2026-12-05T23:30:00Z");
        assertEquals(0, d.modesToday().get(Mode.ANSWER));
        assertEquals(0, d.roleBreaksToday());
        assertEquals(0, d.skipsToday());
    }

    @Test
    void keepsOnlyTheLastErrorsAndLatencies() {
        for (int i = 0; i < 8; i++) d.error("e" + i);
        List<String> errors = d.lastErrors();
        assertEquals(DiagnosticsService.KEEP_ERRORS, errors.size());
        assertEquals(true, errors.get(0).endsWith("e7"));
        for (long i = 0; i < 30; i++) d.latency(i);
        assertEquals(DiagnosticsService.KEEP_LATENCIES, d.latencies().size());
        assertEquals(29L, d.latencies().get(d.latencies().size() - 1));
    }
}
