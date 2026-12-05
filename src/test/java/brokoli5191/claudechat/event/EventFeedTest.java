package brokoli5191.claudechat.event;

import static org.junit.jupiter.api.Assertions.*;

import brokoli5191.claudechat.config.PluginConfig;
import brokoli5191.claudechat.TestClock;
import java.time.Clock;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class EventFeedTest {

    private static PluginConfig.Events cfg(int lines, int minutes) {
        return new PluginConfig.Events(lines, minutes, true, true, true, true);
    }

    @Test
    void formatsTimeInViennaZone() {
        // 2026-07-01T10:30Z is 12:30 in Vienna (CEST).
        TestClock clock = new TestClock(Instant.parse("2026-07-01T10:30:00Z"));
        EventFeed feed = new EventFeed(() -> cfg(20, 60), clock);
        feed.add("Max fell from a high place");
        assertEquals(java.util.List.of("12:30 Max fell from a high place"), feed.snapshot());
    }

    @Test
    void winterTimeIsPlusOne() {
        TestClock clock = new TestClock(Instant.parse("2026-12-01T10:30:00Z"));
        EventFeed feed = new EventFeed(() -> cfg(20, 60), clock);
        feed.add("x joined the game");
        assertEquals("11:30 x joined the game", feed.snapshot().get(0));
    }

    @Test
    void keepsOnlyTheLastLines() {
        TestClock clock = new TestClock(Instant.parse("2026-07-01T10:00:00Z"));
        EventFeed feed = new EventFeed(() -> cfg(3, 60), clock);
        for (int i = 1; i <= 5; i++) feed.add("e" + i);
        var s = feed.snapshot();
        assertEquals(3, s.size());
        assertTrue(s.get(0).endsWith("e3"));
        assertTrue(s.get(2).endsWith("e5"));
    }

    @Test
    void dropsOldEntries() {
        TestClock clock = new TestClock(Instant.parse("2026-07-01T10:00:00Z"));
        EventFeed feed = new EventFeed(() -> cfg(20, 60), clock);
        feed.add("old");
        clock.now = clock.now.plusSeconds(61 * 60);
        feed.add("new");
        var s = feed.snapshot();
        assertEquals(1, s.size());
        assertTrue(s.get(0).endsWith("new"));
    }

    @Test
    void ignoresBlankText() {
        EventFeed feed = new EventFeed(() -> cfg(20, 60), Clock.systemUTC());
        feed.add("  ");
        feed.add(null);
        assertTrue(feed.snapshot().isEmpty());
    }
}
