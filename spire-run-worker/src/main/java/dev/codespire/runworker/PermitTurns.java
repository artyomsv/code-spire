package dev.codespire.runworker;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * How many permits ask the arm and the database at the same time. Each permit has a thread of its own, so without this a
 * burst of them would use up what a cancel needs too. Turns are given in the order of arrival. A permit has none while it
 * only waits, and none once its publisher may work: that takes minutes, and others would lose their permits meanwhile.
 */
final class PermitTurns {

    /** The database pool has 50 connections (Quarkus' default) and a permit uses one at a time, so more than half stay free. */
    static final int AT_ONCE = 20;

    /** How soon a waiting permit sees a stop. */
    private static final long LOOK_MILLIS = 200;

    private final Deque<Object> waiting = new ArrayDeque<>();

    private final Set<Object> taken = new HashSet<>();

    /** @return whether the permit has a turn now, also when it had one before */
    synchronized boolean isTakenAtOnce(Object permit) {
        return taken.contains(permit) || waiting.isEmpty() && isTakenIfFree(permit);
    }

    /** @return false when it may not wait any longer; then it has no turn */
    synchronized boolean take(Object permit, BooleanSupplier mayWait) throws InterruptedException {
        waiting.addLast(permit);
        try {
            while (mayWait.getAsBoolean()) {
                if (waiting.peekFirst() == permit && isTakenIfFree(permit)) {
                    return true;
                }
                wait(LOOK_MILLIS);
            }
            return false;
        } finally {
            waiting.remove(permit);
            notifyAll(); // Another one is the first now.
        }
    }

    synchronized int waitingNow() {
        return waiting.size();
    }

    private boolean isTakenIfFree(Object permit) {
        return taken.size() < AT_ONCE && taken.add(permit);
    }

    /** Also for a permit that has none. */
    synchronized void end(Object permit) {
        if (taken.remove(permit)) {
            notifyAll();
        }
    }
}
