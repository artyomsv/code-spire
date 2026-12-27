package dev.codespire.runworker;

import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/** A question to a runtime, with a time limit: the client of a daemon has none, and a start must not wait for ever. */
final class RuntimeQuestion {

    /** Of a question whose time is over. Null once there was an answer. */
    private Thread asking;

    /** @throws IllegalStateException when the runtime refused or was silent, or has not answered the question before this one */
    synchronized <T> T ask(Supplier<T> asked, Duration limit) {
        if (asking != null && asking.isAlive()) {
            throw new IllegalStateException("the runtime has not answered the question before this one");
        }
        FutureTask<T> question = new FutureTask<>(asked::get);
        asking = Thread.ofPlatform().daemon().name("runtime-question").start(question);
        try {
            T answer = question.get(limit.toMillis(), TimeUnit.MILLISECONDS);
            asking = null;
            return answer;
        } catch (ExecutionException refused) {
            asking = null;
            throw new IllegalStateException("the runtime refused the question", refused.getCause());
        } catch (TimeoutException silent) {
            question.cancel(true);
            throw new IllegalStateException("the runtime did not answer in time", silent);
        } catch (InterruptedException stopped) {
            question.cancel(true);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("the worker stopped while the runtime was asked", stopped);
        }
    }
}
