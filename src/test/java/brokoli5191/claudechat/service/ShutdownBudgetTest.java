package brokoli5191.claudechat.service;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class ShutdownBudgetTest {

    /** A clock that only moves when a step "waits". */
    private long now;

    private ShutdownBudget budget() {
        return new ShutdownBudget(Duration.ofSeconds(5), () -> now);
    }

    @Test
    void totalStaysWithinTheBudgetEvenIfEveryStepWantsItsFullTime() {
        ShutdownBudget b = budget();
        List<Duration> granted = new ArrayList<>();
        long start = now;
        for (int i = 0; i < 3; i++) {
            b.step(
                    remaining -> {
                        granted.add(remaining);
                        // The step would like to wait 5 s, but may only wait what it was given.
                        now += Math.min(Duration.ofSeconds(5).toNanos(), remaining.toNanos());
                    });
        }
        assertEquals(Duration.ofSeconds(5), granted.get(0));
        assertEquals(Duration.ZERO, granted.get(1));
        assertEquals(Duration.ZERO, granted.get(2));
        assertTrue(now - start <= Duration.ofSeconds(5).toNanos());
    }

    @Test
    void eachStepGetsTheRemainder() {
        ShutdownBudget b = budget();
        List<Duration> granted = new ArrayList<>();
        for (long used : new long[] {1, 2, 1}) {
            b.step(
                    remaining -> {
                        granted.add(remaining);
                        now += Duration.ofSeconds(used).toNanos();
                    });
        }
        assertEquals(
                List.of(Duration.ofSeconds(5), Duration.ofSeconds(4), Duration.ofSeconds(2)), granted);
        assertEquals(Duration.ofSeconds(1), b.remaining());
    }

    @Test
    void remainingNeverGoesNegative() {
        ShutdownBudget b = budget();
        now += Duration.ofSeconds(60).toNanos();
        assertEquals(Duration.ZERO, b.remaining());
    }

    @Test
    void aFailingStepDoesNotStopTheNextOnes() {
        ShutdownBudget b = budget();
        boolean[] ran = {false};
        b.step(
                r -> {
                    throw new IllegalStateException("boom");
                });
        b.step(r -> ran[0] = true);
        assertTrue(ran[0]);
    }

    @Test
    void realTimeWaitingStepsStayWithinTheBudget() throws Exception {
        // The real steps with real waiting: a chat service with a running API call that never
        // finishes would wait the whole 5 s, the HTTP client and the database get what is left.
        long start = System.nanoTime();
        ShutdownBudget b = new ShutdownBudget(Duration.ofMillis(300));
        for (int i = 0; i < 3; i++) {
            b.step(
                    remaining -> {
                        try {
                            Thread.sleep(remaining.toMillis()); // wants "its full time"
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    });
        }
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
        assertTrue(elapsedMs < 300 + 150, "took " + elapsedMs + " ms");
    }
}
