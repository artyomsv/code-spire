package dev.codespire.runworker;

import org.jboss.logging.Logger;

import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/**
 * Work over the network that may be left at any moment. It runs in a virtual thread of its own, because an interrupt ends a
 * blocked read there and not in a pool's thread. The caller waits, looks at the clock, and asks whether anybody still wants it.
 */
final class WatchedWork {

    private static final Logger LOG = Logger.getLogger(WatchedWork.class);

    /** The question can be a read of the database, so it is not asked more often. */
    static final Duration ASK_EVERY = Duration.ofSeconds(1);

    /** So many questions in a row may fail: a short fault of the database does not throw away minutes of work. */
    static final int FAILED_QUESTIONS = 5;

    private WatchedWork() {
    }

    /**
     * @param isWanted asked each second; false ends the work, and so does one that fails too often in a row
     * @throws ExecutionException with what the work threw
     * @throws NoCheckImages when the time is over, when nobody wants the work, or when the caller is interrupted. The work
     *                       may still need a moment to end, and what it leaves then is whole or unused
     */
    static <T> T run(Callable<T> work, Duration limit, BooleanSupplier isWanted) throws ExecutionException {
        long deadline = System.nanoTime() + limit.toNanos();
        BooleanSupplier question = new PatientQuestion(isWanted);
        FutureTask<T> task = new FutureTask<>(work);
        Thread.ofVirtual().name("check-images").start(task);
        try {
            while (true) {
                long left = deadline - System.nanoTime();
                if (left <= 0) {
                    throw new NoCheckImages(NoCheckImages.Why.OUT_OF_TIME);
                }
                if (isDone(task, Math.min(left, ASK_EVERY.toNanos()))) {
                    return task.get();
                }
                if (!question.getAsBoolean()) {
                    throw new NoCheckImages(NoCheckImages.Why.NOT_WANTED);
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new NoCheckImages(NoCheckImages.Why.NOT_WANTED);
        } finally {
            task.cancel(true);
        }
    }

    /** A question that failed is no answer, so the work goes on and the next question decides. */
    static final class PatientQuestion implements BooleanSupplier {

        private final BooleanSupplier question;

        private int failed;

        PatientQuestion(BooleanSupplier question) {
            this.question = question;
        }

        @Override
        public boolean getAsBoolean() {
            try {
                boolean answer = question.getAsBoolean();
                failed = 0;
                return answer;
            } catch (RuntimeException unanswered) {
                failed++;
                LOG.warnf("could not ask whether the images of a check are still wanted (%d in a row)", failed);
                if (failed > FAILED_QUESTIONS) {
                    throw unanswered;
                }
                return true;
            }
        }
    }

    private static boolean isDone(FutureTask<?> task, long nanos) throws InterruptedException, ExecutionException {
        try {
            task.get(nanos, TimeUnit.NANOSECONDS);
            return true;
        } catch (TimeoutException notYet) {
            return false;
        }
    }
}
