package dev.codespire.runtime.docker;

import dev.codespire.secrets.WithoutText;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * The id that a daemon gives itself. It is asked twice: Podman makes a new one for each question, and a name that changes
 * would make every row of this host look like one of another host.
 */
final class DaemonId {

    private static final System.Logger LOG = System.getLogger(DaemonId.class.getName());

    /** The client has no limit of its own, and a worker that starts must not wait for ever. */
    private static final Duration LIMIT = Duration.ofSeconds(10);

    private DaemonId() {
    }

    static Optional<String> of(Supplier<String> question) {
        return of(question, LIMIT);
    }

    /** @param limit for each of the two questions */
    static Optional<String> of(Supplier<String> question, Duration limit) {
        Optional<String> first = answer(question, limit);
        Optional<String> second = first.isEmpty() ? first : answer(question, limit);
        if (second.isPresent() && !second.equals(first)) {
            LOG.log(System.Logger.Level.WARNING, "the daemon gave two different ids to two questions, so it has no name");
            return Optional.empty();
        }
        return second;
    }

    private static Optional<String> answer(Supplier<String> question, Duration limit) {
        FutureTask<String> asked = new FutureTask<>(question::get);
        Thread.ofPlatform().daemon().name("daemon-id").start(asked);
        try {
            Optional<String> id = Optional.ofNullable(asked.get(limit.toMillis(), TimeUnit.MILLISECONDS)).map(String::strip)
                    .filter(text -> !text.isEmpty());
            if (id.isEmpty()) {
                LOG.log(System.Logger.Level.WARNING, "the daemon answered the question for its id with none");
            }
            return id;
        } catch (ExecutionException refused) {
            LOG.log(System.Logger.Level.WARNING, "the daemon refused the question for its id",
                    WithoutText.of(refused.getCause()));
        } catch (TimeoutException silent) {
            asked.cancel(true);
            LOG.log(System.Logger.Level.WARNING, "the daemon did not say its id within " + limit);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
        return Optional.empty();
    }
}
