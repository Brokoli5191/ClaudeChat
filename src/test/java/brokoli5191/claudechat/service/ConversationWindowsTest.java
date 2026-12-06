package brokoli5191.claudechat.service;

import static org.junit.jupiter.api.Assertions.*;

import brokoli5191.claudechat.TestClock;
import brokoli5191.claudechat.config.PluginConfig;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ConversationWindowsTest {

    private static final UUID P = UUID.randomUUID();
    private final TestClock clock = new TestClock(Instant.parse("2026-12-05T12:00:00Z"));
    private PluginConfig.Conversation cfg = new PluginConfig.Conversation(60, 3);
    private final ConversationWindows w = new ConversationWindows(() -> cfg, clock);

    @Test
    void closedUntilOpened() {
        assertFalse(w.isOpen(P));
        w.open(P);
        assertTrue(w.isOpen(P));
        assertFalse(w.isOpen(UUID.randomUUID()), "windows belong to one player");
    }

    @Test
    void timesOutAfterWindowSeconds() {
        w.open(P);
        clock.now = clock.now.plusSeconds(59);
        assertTrue(w.isOpen(P));
        clock.now = clock.now.plusSeconds(1);
        assertFalse(w.isOpen(P));
    }

    @Test
    void extendRestartsTheTimerFromNow() {
        w.open(P);
        clock.now = clock.now.plusSeconds(50);
        assertTrue(w.beginContinue(P));
        w.extend(P);
        clock.now = clock.now.plusSeconds(59);
        assertTrue(w.isOpen(P));
        assertEquals(1, w.snapshot().get(0).secondsLeft());
    }

    @Test
    void endsAfterMaxTurns() {
        w.open(P);
        for (int i = 0; i < 3; i++) {
            assertTrue(w.beginContinue(P), "turn " + i);
            w.extend(P);
        }
        assertFalse(w.isOpen(P));
        assertFalse(w.beginContinue(P));
        assertTrue(w.snapshot().isEmpty());
    }

    @Test
    void openResetsTheTurnCounter() {
        w.open(P);
        w.beginContinue(P);
        w.beginContinue(P);
        w.open(P);
        assertEquals(0, w.snapshot().get(0).turns());
        assertEquals(3, w.snapshot().get(0).maxTurns());
    }

    @Test
    void extendDoesNotReviveAClosedWindow() {
        w.open(P);
        w.close(P);
        w.extend(P);
        assertFalse(w.isOpen(P));
    }

    @Test
    void zeroSecondsOrZeroTurnsDisableWindows() {
        cfg = new PluginConfig.Conversation(0, 8);
        w.open(P);
        assertFalse(w.isOpen(P));
        cfg = new PluginConfig.Conversation(60, 0);
        w.open(P);
        assertFalse(w.isOpen(P));
    }

    @Test
    void lookupIsThreadSafeUnderConcurrentUse() throws Exception {
        w.open(P);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(4);
        try {
            var tasks = new java.util.ArrayList<java.util.concurrent.Future<?>>();
            for (int t = 0; t < 4; t++) {
                tasks.add(
                        pool.submit(
                                () -> {
                                    for (int i = 0; i < 20_000; i++) {
                                        w.isOpen(P);
                                        if (i % 100 == 0) w.open(UUID.randomUUID());
                                    }
                                }));
            }
            for (var f : tasks) f.get();
        } finally {
            pool.shutdownNow();
        }
        assertTrue(w.isOpen(P));
    }

    @Test
    void aSkipKeepsTheDeadlineAndCountsAsATurn() {
        w.open(P);
        clock.now = clock.now.plusSeconds(30);
        assertTrue(w.beginContinue(P));
        w.skip(P);
        assertTrue(w.isOpen(P));
        assertEquals(30, w.snapshot().get(0).secondsLeft(), "timer not extended");
        assertEquals(1, w.snapshot().get(0).turns());
        clock.now = clock.now.plusSeconds(30);
        assertFalse(w.isOpen(P), "the old deadline still applies");
    }

    @Test
    void skipsUseUpMaxTurns() {
        cfg = new PluginConfig.Conversation(60, 2);
        w.open(P);
        assertTrue(w.beginContinue(P));
        w.skip(P);
        assertTrue(w.beginContinue(P));
        w.extend(P); // an answer: no second skip in a row, but the turns are used up
        assertFalse(w.isOpen(P));
    }

    @Test
    void twoSkipsInARowCloseAnAnswerInBetweenResets() {
        cfg = new PluginConfig.Conversation(60, 10);
        w.open(P);
        assertTrue(w.beginContinue(P));
        w.skip(P);
        assertTrue(w.beginContinue(P));
        w.skip(P);
        assertFalse(w.isOpen(P));

        w.open(P);
        assertTrue(w.beginContinue(P));
        w.skip(P);
        assertTrue(w.beginContinue(P));
        w.extend(P);
        assertTrue(w.beginContinue(P));
        w.skip(P);
        assertTrue(w.isOpen(P));
    }
}
