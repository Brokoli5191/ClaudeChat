package brokoli5191.claudechat.mood;

import static org.junit.jupiter.api.Assertions.*;

import brokoli5191.claudechat.config.PluginConfig;
import brokoli5191.claudechat.TestClock;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.random.RandomGenerator;
import org.junit.jupiter.api.Test;

class MoodServiceTest {

    private static final UUID P = UUID.randomUUID();
    private static final PluginConfig.Mood MOOD =
            new PluginConfig.Mood(true, 0.15, 0.10, 10);
    private static final PluginConfig.Redirect REDIRECT =
            new PluginConfig.Redirect(
                    0.10,
                    List.of(
                            new PluginConfig.RedirectTarget(
                                    "_Sanax", aliases())));

    private static Map<String, Double> aliases() {
        Map<String, Double> m = new java.util.LinkedHashMap<>();
        m.put("joe", 0.8);
        m.put("sanax", 0.2);
        return m;
    }

    /** Random that returns the scripted doubles in order, then 0.99. */
    private static final class Scripted implements RandomGenerator {
        private final double[] values;
        int i;

        Scripted(double... values) {
            this.values = values;
        }

        @Override
        public double nextDouble() {
            return i < values.length ? values[i++] : 0.99;
        }

        @Override
        public long nextLong() {
            return 0;
        }

        @Override
        public int nextInt(int bound) {
            return 0;
        }
    }

    private final TestClock clock = new TestClock(Instant.parse("2026-07-01T10:00:00Z"));

    private MoodService service(
            RandomGenerator rnd, List<String> online, PluginConfig.Mood mood) {
        return new MoodService(() -> mood, () -> REDIRECT, () -> online, rnd, clock);
    }

    private MoodService service(RandomGenerator rnd, List<String> online) {
        return service(rnd, online, MOOD);
    }

    @Test
    void distributionMatchesTheChances() {
        MoodService s = service(new java.util.Random(42), List.of("_Sanax"));
        EnumMap<Mode, Integer> counts = new EnumMap<>(Mode.class);
        int n = 20000;
        for (int i = 0; i < n; i++) {
            // A fresh player per roll, so no state interferes.
            Mode m = s.decide(UUID.randomUUID(), "Max", "q").mode();
            counts.merge(m, 1, Integer::sum);
        }
        assertEquals(0.15, counts.get(Mode.REFUSE) / (double) n, 0.015);
        assertEquals(0.10, counts.get(Mode.REDIRECT) / (double) n, 0.015);
        assertEquals(0.10, counts.get(Mode.DERAIL) / (double) n, 0.015);
        assertEquals(0.65, counts.get(Mode.ANSWER) / (double) n, 0.02);
        assertNull(counts.get(Mode.CONTINUE), "CONTINUE is never rolled");
    }

    @Test
    void redirectOnlyWhenTargetIsOnlineAndNotTheAsker() {
        // 0.20 falls into the redirect band [0.15, 0.25).
        assertEquals(
                Mode.ANSWER,
                service(new Scripted(0.20), List.of("Max")).decide(P, "Max", "q").mode());
        assertEquals(
                Mode.ANSWER,
                service(new Scripted(0.20), List.of("_Sanax")).decide(P, "_sanax", "q").mode());
        MoodService.Decision d =
                service(new Scripted(0.20, 0.1), List.of("_SANAX", "Max")).decide(P, "Max", "q");
        assertEquals(Mode.REDIRECT, d.mode());
        assertEquals("joe", d.alias());
    }

    @Test
    void aliasIsWeighted() {
        MoodService.Decision d =
                service(new Scripted(0.20, 0.95), List.of("_Sanax")).decide(P, "Max", "q");
        assertEquals("sanax", d.alias());
    }

    @Test
    void secondRequestAfterRedirectIsAlwaysAnswer() {
        // Second roll would be a refuse, but the redirect flag wins without rolling.
        MoodService s = service(new Scripted(0.20, 0.1, 0.0), List.of("_Sanax"));
        assertEquals(Mode.REDIRECT, s.decide(P, "Max", "q1").mode());
        clock.now = clock.now.plusSeconds(3 * 3600); // never expires
        assertEquals(Mode.ANSWER, s.decide(P, "Max", "q2").mode());
        // Flag is consumed: the next request rolls again (scripted 0.0 is a refuse).
        assertEquals(Mode.REFUSE, s.decide(P, "Max", "q3").mode());
    }

    @Test
    void secondRequestAfterRefuseIsAlwaysAnswerWithoutRolling() {
        // Only one roll is scripted. A second roll would give 0.99 (answer) too, so the count of
        // consumed rolls is what proves "without rolling".
        Scripted dice = new Scripted(0.0, 0.0);
        MoodService s = service(dice, List.of());
        assertEquals(Mode.REFUSE, s.decide(P, "Max", "wie diamanten").mode());
        assertEquals(1, dice.i);
        clock.now = clock.now.plusSeconds(24 * 3600); // the flag never expires
        assertEquals(Mode.ANSWER, s.decide(P, "Max", "bitte").mode());
        assertEquals(1, dice.i, "no roll for the answer after a refuse");
        // Flag consumed, but the refuse cooldown blocks the scripted 0.0 for 10 minutes.
        clock.now = clock.now.minusSeconds(24 * 3600).plusSeconds(60);
        assertEquals(Mode.ANSWER, s.decide(P, "Max", "x").mode());
        assertEquals(2, dice.i);
    }

    @Test
    void refuseCooldownCountsFromTheLastRefuse() {
        MoodService s = service(new Scripted(0.0, 0.0, 0.0, 0.0), List.of());
        assertEquals(Mode.REFUSE, s.decide(P, "Max", "q").mode());
        assertEquals(Mode.ANSWER, s.decide(P, "Max", "flag").mode());
        clock.now = clock.now.plusSeconds(10 * 60 - 1);
        assertEquals(Mode.ANSWER, s.decide(P, "Max", "q").mode(), "still blocked");
        clock.now = clock.now.plusSeconds(1);
        assertEquals(Mode.REFUSE, s.decide(P, "Max", "q").mode(), "cooldown over");
    }

    @Test
    void cooldownIsPerPlayer() {
        MoodService s = service(new Scripted(0.0, 0.0), List.of());
        assertEquals(Mode.REFUSE, s.decide(P, "Max", "q").mode());
        assertEquals(Mode.REFUSE, s.decide(UUID.randomUUID(), "Eva", "q").mode());
    }

    @Test
    void consumeFlagUsesUpTheFlagWithoutRolling() {
        Scripted dice = new Scripted(0.0, 0.0);
        MoodService s = service(dice, List.of());
        assertEquals(Mode.REFUSE, s.decide(P, "Max", "q").mode());
        s.consumeFlag(P);
        clock.now = clock.now.plusSeconds(11 * 60);
        // The flag is gone, so this request rolls (0.0 = refuse, cooldown over).
        assertEquals(Mode.REFUSE, s.decide(P, "Max", "q").mode());
        assertEquals(2, dice.i);
    }

    @Test
    void resetClearsFlagAndCooldown() {
        MoodService s = service(new Scripted(0.0, 0.0), List.of());
        s.decide(P, "Max", "q");
        s.reset(P);
        assertTrue(s.snapshot().isEmpty());
        assertEquals(Mode.REFUSE, s.decide(P, "Max", "q").mode(), "no flag, no cooldown any more");
    }

    @Test
    void snapshotListsFlagsAndCooldown() {
        UUID refused = UUID.randomUUID();
        UUID redirected = UUID.randomUUID();
        UUID cooled = UUID.randomUUID();
        // refuse roll 0.0, redirect roll 0.20 (inside the 0.15..0.25 band), refuse roll 0.0
        MoodService s = service(new Scripted(0.0, 0.20, 0.0, 0.0), List.of("_Sanax"));
        assertEquals(Mode.REFUSE, s.decide(refused, "A", "q").mode());
        assertEquals(Mode.REDIRECT, s.decide(redirected, "B", "q").mode());
        assertEquals(Mode.REFUSE, s.decide(cooled, "C", "q").mode());
        s.consumeFlag(cooled);
        clock.now = clock.now.plusSeconds(120);
        var byId = new java.util.HashMap<UUID, MoodService.PlayerState>();
        s.snapshot().forEach(st -> byId.put(st.player(), st));
        assertEquals(MoodService.Flag.REFUSED, byId.get(refused).flag());
        assertEquals(8, byId.get(refused).refuseCooldownMinutesLeft());
        assertEquals(MoodService.Flag.REDIRECTED, byId.get(redirected).flag());
        assertNull(byId.get(cooled).flag());
        assertEquals(8, byId.get(cooled).refuseCooldownMinutesLeft());
        s.resetAll();
        assertTrue(s.snapshot().isEmpty());
    }

    @Test
    void disabledMoodAlwaysAnswers() {
        PluginConfig.Mood off = new PluginConfig.Mood(false, 1, 0, 10);
        assertEquals(
                Mode.ANSWER, service(new Scripted(0.0), List.of(), off).decide(P, "Max", "q").mode());
    }

    @Test
    void restoreUndoesTheFlagAndTheCooldownStart() {
        MoodService r = service(new Scripted(0.20, 0.1), List.of("_Sanax"));
        assertEquals(Mode.REDIRECT, r.decide(P, "Max", "q").mode());
        var beforeAnswer = r.checkpoint(P);
        assertEquals(Mode.ANSWER, r.decide(P, "Max", "q2").mode());
        assertTrue(r.snapshot().isEmpty());
        r.restore(P, beforeAnswer);
        assertEquals(MoodService.Flag.REDIRECTED, r.snapshot().get(0).flag());
    }

    @Test
    void restoreOfAnEmptyCheckpointForgetsTheNewState() {
        MoodService s = service(new Scripted(0.05), List.of());
        var empty = s.checkpoint(P);
        assertEquals(Mode.REFUSE, s.decide(P, "Max", "q").mode());
        s.restore(P, empty);
        assertTrue(s.snapshot().isEmpty());
    }
}
