package brokoli5191.claudechat.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import brokoli5191.claudechat.config.PluginConfig;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

class ChannelContextTest {

    private static final class MutableClock extends Clock {
        long now = 1_000_000;

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(now);
        }
    }

    @Test
    void keepsOnlyTheNewestLines() {
        MutableClock clock = new MutableClock();
        ChannelContext c = new ChannelContext(() -> new PluginConfig.PublicContext(3, 10), clock);
        for (int i = 1; i <= 5; i++) c.add("Max", "m" + i);
        assertEquals(List.of("<Max> m3", "<Max> m4", "<Max> m5"), c.snapshot());
    }

    @Test
    void dropsLinesOlderThanMaxAge() {
        MutableClock clock = new MutableClock();
        ChannelContext c = new ChannelContext(() -> new PluginConfig.PublicContext(15, 10), clock);
        c.add("Max", "alt");
        clock.now += 9 * 60_000;
        c.add("Claude", "na");
        clock.now += 2 * 60_000;
        assertEquals(List.of("<Claude> na"), c.snapshot());
    }

    @Test
    void newlinesBecomeSpaces() {
        ChannelContext c =
                new ChannelContext(() -> new PluginConfig.PublicContext(15, 10), new MutableClock());
        c.add("Max", "a\nb");
        assertEquals(List.of("<Max> a b"), c.snapshot());
    }

    @Test
    void survivesConcurrentWriters() throws Exception {
        ChannelContext c =
                new ChannelContext(() -> new PluginConfig.PublicContext(15, 10), new MutableClock());
        Thread[] ts = new Thread[4];
        for (int t = 0; t < ts.length; t++) {
            int id = t;
            ts[t] =
                    new Thread(
                            () -> {
                                for (int i = 0; i < 500; i++) {
                                    c.add("P" + id, "x" + i);
                                    c.snapshot();
                                }
                            });
            ts[t].start();
        }
        for (Thread t : ts) t.join();
        assertEquals(15, c.snapshot().size());
    }
}
