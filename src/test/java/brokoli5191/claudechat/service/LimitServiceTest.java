package brokoli5191.claudechat.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import brokoli5191.claudechat.TestClock;
import brokoli5191.claudechat.config.PluginConfig;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LimitServiceTest {

    private final TestClock clock = new TestClock(Instant.parse("2026-12-05T12:00:00Z"));
    private int cooldown = 5;
    private int concurrent = 3;
    private final LimitService s =
            new LimitService(
                    () -> new PluginConfig.Limits(cooldown, concurrent, 3.0, "Europe/Vienna"), clock);

    @Test
    void cooldownCountsDownAndExpires() {
        UUID a = UUID.randomUUID();
        assertEquals(0, s.cooldownRemaining(a, false));
        s.startCooldown(a, false);
        clock.now = clock.now.plusMillis(1500);
        assertEquals(4, s.cooldownRemaining(a, false));
        clock.now = clock.now.plusMillis(3500);
        assertEquals(0, s.cooldownRemaining(a, false));
        s.startCooldown(a, false);
        assertEquals(5, s.cooldownRemaining(a, false));
    }

    @Test
    void checkingDoesNotStartTheCooldown() {
        UUID a = UUID.randomUUID();
        assertEquals(0, s.cooldownRemaining(a, false));
        assertEquals(0, s.cooldownRemaining(a, false));
    }

    @Test
    void cooldownIsPerPlayerAndBypassable() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        s.startCooldown(a, false);
        assertEquals(0, s.cooldownRemaining(b, false));
        assertTrue(s.cooldownRemaining(a, false) > 0);
        assertEquals(0, s.cooldownRemaining(a, true));
        s.startCooldown(b, true);
        assertEquals(0, s.cooldownRemaining(b, false));
    }

    @Test
    void zeroCooldownDisablesIt() {
        cooldown = 0;
        UUID a = UUID.randomUUID();
        s.startCooldown(a, false);
        assertEquals(0, s.cooldownRemaining(a, false));
    }

    @Test
    void onlyOneRequestInFlightPerPlayer() {
        UUID a = UUID.randomUUID();
        assertTrue(s.beginRequest(a));
        assertFalse(s.beginRequest(a));
        assertTrue(s.beginRequest(UUID.randomUUID()));
        s.endRequest(a);
        assertTrue(s.beginRequest(a));
    }

    @Test
    void semaphoreHasThreePermitsAndRefusesTheFourth() {
        assertTrue(s.tryAcquireGlobal());
        assertTrue(s.tryAcquireGlobal());
        assertTrue(s.tryAcquireGlobal());
        assertFalse(s.tryAcquireGlobal());
        s.releaseGlobal();
        assertTrue(s.tryAcquireGlobal());
    }

    @Test
    void changedMaxConcurrentAppliesWithoutLosingHeldPermits() {
        assertTrue(s.tryAcquireGlobal());
        assertTrue(s.tryAcquireGlobal());
        assertTrue(s.tryAcquireGlobal());
        concurrent = 1;
        assertFalse(s.tryAcquireGlobal());
        s.releaseGlobal();
        s.releaseGlobal();
        assertFalse(s.tryAcquireGlobal());
        s.releaseGlobal();
        assertTrue(s.tryAcquireGlobal());
        concurrent = 2;
        assertTrue(s.tryAcquireGlobal());
    }

    // Phase 9: two players at once, failure paths release their slots

    @Test
    void twoPlayersAtOnceAreIndependentAndReleaseOnEnd() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        LimitService svc = s;
        assertTrue(svc.beginRequest(a));
        assertTrue(svc.beginRequest(b));
        assertFalse(svc.beginRequest(a));
        assertTrue(svc.tryAcquireGlobal());
        assertTrue(svc.tryAcquireGlobal());
        svc.releaseGlobal();
        svc.releaseGlobal();
        svc.endRequest(a);
        assertTrue(svc.beginRequest(a), "a failed or finished request frees the player");
        assertTrue(svc.inFlight(b));
    }
}
