package brokoli5191.claudechat.service;

import java.time.Duration;
import java.util.function.LongSupplier;

/**
 * One time budget shared by the steps of {@code onDisable} (spec 8). Every step gets what is left
 * of the budget at the moment it starts, so the sequence as a whole never waits longer than the
 * budget, however long each step would like to wait.
 */
public final class ShutdownBudget {

    /** One shutdown step. It must not wait longer than {@code remaining}. */
    @FunctionalInterface
    public interface Step {
        void run(Duration remaining);
    }

    private final long deadline;
    private final LongSupplier nanoTime;

    public ShutdownBudget(Duration total) {
        this(total, System::nanoTime);
    }

    /** With an injectable clock for tests. */
    public ShutdownBudget(Duration total, LongSupplier nanoTime) {
        this.nanoTime = nanoTime;
        this.deadline = nanoTime.getAsLong() + Math.max(0L, total.toNanos());
    }

    /** What is left of the budget, never negative. */
    public Duration remaining() {
        return Duration.ofNanos(Math.max(0L, deadline - nanoTime.getAsLong()));
    }

    /** Runs the step with the remaining budget. A failing step does not stop the next ones. */
    public void step(Step step) {
        try {
            step.run(remaining());
        } catch (RuntimeException e) {
            // Shutdown must go on: the later steps (closing the database) still have to run.
        }
    }
}
