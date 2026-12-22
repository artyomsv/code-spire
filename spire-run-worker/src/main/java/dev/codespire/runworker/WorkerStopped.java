package dev.codespire.runworker;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * The worker began to stop while a thread worked for a build, a {@code /fix} or a check, so that thread ends as if the
 * process had been killed there: it removes, records and reports nothing, and the next worker's recovery answers.
 *
 * <p>The stop interrupts the thread, and an interrupted wait looks like a run that failed: a kill of the agent, a check
 * that exited with a code, a unit that did not start. Nothing after such a wait may call it a result.
 *
 * <p>An {@link Error}, although nothing is broken: between the wait and the top of the thread are many handlers that
 * turn a {@link RuntimeException} into the run's result, and each of them must let this one pass. Only the consumers of
 * the build lane, and the publication of a held build, catch it.
 */
final class WorkerStopped extends Error {

    private static final long serialVersionUID = 1L;

    private WorkerStopped() {
        super("the run worker is stopping", null, false, false);
    }

    /** @throws WorkerStopped when this run is one that a stop leaves as it is ({@link RunRegistry#isAbandoned}) */
    static void check(BooleanSupplier isAbandoned) {
        if (isAbandoned.getAsBoolean()) {
            throw new WorkerStopped();
        }
    }

    /** What {@code wait} answered or threw, unless the worker began to stop meanwhile: then neither says anything. */
    static <T> T after(BooleanSupplier isAbandoned, Supplier<T> wait) {
        try {
            return wait.get();
        } finally {
            check(isAbandoned);
        }
    }
}
