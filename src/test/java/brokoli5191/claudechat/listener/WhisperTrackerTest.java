package brokoli5191.claudechat.listener;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class WhisperTrackerTest {

    private static final class MutableClock extends Clock {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId z) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private final MutableClock clock = new MutableClock();
    private final WhisperTracker tracker = new WhisperTracker(clock);
    private final UUID a = UUID.randomUUID();
    private final UUID b = UUID.randomUUID();

    @Test
    void inactiveWithoutWhisper() {
        assertFalse(tracker.replyActive(a, 5));
    }

    @Test
    void activeWithinWindowExpiresAfter() {
        tracker.markClaude(a);
        clock.now = clock.now.plus(Duration.ofMinutes(5));
        assertTrue(tracker.replyActive(a, 5));
        clock.now = clock.now.plusSeconds(1);
        assertFalse(tracker.replyActive(a, 5));
    }

    @Test
    void whisperingSomeoneElseClears() {
        tracker.markClaude(a);
        tracker.clear(a);
        assertFalse(tracker.replyActive(a, 5));
    }

    @Test
    void playersAreIndependent() {
        tracker.markClaude(a);
        assertFalse(tracker.replyActive(b, 5));
        assertTrue(tracker.replyActive(a, 5));
    }

    @Test
    void markRefreshesWindow() {
        tracker.markClaude(a);
        clock.now = clock.now.plus(Duration.ofMinutes(4));
        tracker.markClaude(a);
        clock.now = clock.now.plus(Duration.ofMinutes(4));
        assertTrue(tracker.replyActive(a, 5));
    }
}
