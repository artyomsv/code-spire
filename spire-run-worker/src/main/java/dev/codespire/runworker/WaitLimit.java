package dev.codespire.runworker;

import java.time.Duration;

/** The time that one wait may take, counted from when it is made. */
final class WaitLimit {
    private final long deadline;

    private WaitLimit(long deadline) {
        this.deadline = deadline;
    }

    static WaitLimit of(Duration limit) {
        return new WaitLimit(System.nanoTime() + limit.toNanos());
    }

    boolean isOver() {
        return System.nanoTime() - deadline >= 0;
    }

    /** Never negative. */
    Duration left() {
        return Duration.ofNanos(Math.max(0, deadline - System.nanoTime()));
    }

    /** Sleeps, but not past the limit. @return false when interrupted, with the flag set again */
    boolean pause(Duration pause) {
        Duration left = left();
        try {
            Thread.sleep(pause.compareTo(left) < 0 ? pause : left);
            return true;
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
