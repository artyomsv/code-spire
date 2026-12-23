package dev.codespire.publisher;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * What the gate of a held build does for the build store, after it printed its checkpoint: it proves the one bundle that
 * may go there, and with a signed link it sends it. The build is finished by then, so nothing here may cost it: this work
 * runs on a thread of its own and is left when its time is over, and the gate ends with its own answer whatever happened.
 */
final class GateUpload {

    /** The work asks its budget itself. This is for work that hangs where it cannot ask, and it is inside the arm's reserve. */
    private static final Duration GRACE = Duration.ofSeconds(5);

    private final Map<String, String> env;

    /** Null when the variable is no number. */
    private final StoreBudget budget;

    private GateUpload(Map<String, String> env, StoreBudget budget) {
        this.env = env;
        this.budget = budget;
    }

    /** Called at the start of the process, because the budget counts from there. Never throws. */
    static GateUpload startedNow(Map<String, String> env) {
        if (!isAsked(env)) {
            return new GateUpload(env, null);
        }
        try {
            return new GateUpload(env, StoreBudget.startedNow(env));
        } catch (IllegalArgumentException notANumber) {
            return new GateUpload(env, null);
        }
    }

    private static boolean isAsked(Map<String, String> env) {
        String link = env.get(StoreSettings.PUT_URL);
        return link != null && !link.isBlank();
    }

    /** Proves and sends, and says how it ended. Never throws, and never holds the gate longer than its budget and a grace. */
    void run(StoreBundle bundle, String head, OutcomeWriter outcome) {
        if (!bundle.isAskedFor(head)) {
            return;
        }
        if (!isAsked(env)) {
            guarded(StoreBudget.of(StoreBundle.LIMIT, System::nanoTime), outcome, (limit, lines) -> bundle.report(head, limit, lines));
        } else if (budget == null) {
            outcome.storeFailed(HandoffUpload.MISCONFIGURED);
        } else {
            guarded(budget, outcome, (limit, lines) -> bundle.report(head, limit, lines)
                    .ifPresent(sha256 -> new HandoffUpload(env, limit).run(sha256, lines)));
        }
    }

    /** What is done for the store, which writes its lines to {@code lines}. */
    @FunctionalInterface
    interface Work {
        void run(StoreBudget limit, OutcomeWriter lines);
    }

    /**
     * The lines are written only once the work has ended, so work that was left cannot write beside the gate's last line.
     * Whatever it throws, an {@link OutOfMemoryError} too, ends its thread alone; its text is not printed, because it may
     * hold the link.
     */
    static void guarded(StoreBudget limit, OutcomeWriter outcome, Work work) {
        ByteArrayOutputStream written = new ByteArrayOutputStream();
        OutcomeWriter lines = outcome.to(new PrintStream(written, true, StandardCharsets.UTF_8));
        AtomicBoolean isDone = new AtomicBoolean();
        Thread worker = Thread.ofPlatform().daemon().name("build-store").uncaughtExceptionHandler((thread, thrown) -> { })
                .unstarted(() -> {
                    work.run(limit, lines);
                    isDone.set(true);
                });
        try {
            Duration left = limit.left();
            worker.start();
            if (!worker.join(left.plus(GRACE))) {
                outcome.storeFailed(StoreUnavailableException.NO_TIME);
            } else if (isDone.get()) {
                outcome.copy(written.toString(StandardCharsets.UTF_8));
            } else {
                outcome.storeFailed(StoreUnavailableException.OTHER);
            }
        } catch (StoreUnavailableException noTime) {
            outcome.storeFailed(noTime.why());
        } catch (InterruptedException stopping) {
            Thread.currentThread().interrupt();
            outcome.storeFailed(StoreUnavailableException.OTHER);
        }
    }
}
