package dev.codespire.orchestrator.work;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeoutException;

/** All reads for one evidence request share the same deadline and retry decision. */
final class CheckReadTasks {
    private final ExecutorService reads = Executors.newVirtualThreadPerTaskExecutor();
    private final long deadline;
    private volatile boolean retryable;

    CheckReadTasks(long deadline) { this.deadline = deadline; }

    boolean retryable() { return retryable || deadline - System.nanoTime() <= 0; }

    // close() would wait past the deadline for an adapter ignoring interruption.
    void cancel() { reads.shutdownNow(); }

    <T> CheckRead<T> submit(CheckRead.Name name, Callable<T> task) {
        return submit(name, task, null);
    }

    <T> CheckRead<T> submit(CheckRead.Name name, Callable<T> task, CheckRead.Recovery<T> recovery) {
        return new CheckRead<>(name, reads.submit(inTime(task)), recovery);
    }

    private <T> Callable<T> inTime(Callable<T> task) {
        return () -> {
            if (deadline - System.nanoTime() <= 0) throw new TimeoutException();
            T answer;
            try {
                answer = task.call();
            } catch (Exception failure) {
                if (WorkReviewChecks.transientFailure(failure)) retryable = true;
                throw failure;
            }
            if (deadline - System.nanoTime() <= 0) throw new TimeoutException();
            return answer;
        };
    }
}
