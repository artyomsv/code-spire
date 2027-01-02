package dev.codespire.runtime.docker;

import com.github.dockerjava.api.exception.NotModifiedException;
import dev.codespire.runtime.VerifyRun;
import dev.codespire.runtime.docker.DockerCheckImages.Answer;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.IntFunction;
import java.util.function.LongSupplier;

/** Prepare and every check spend one budget. Each container has its own start-to-exit measurement. */
final class DockerVerifyExecution {
    private static final System.Logger LOG = System.getLogger(DockerVerifyUnits.class.getName());
    static final VerifyRun.Check NEVER_RAN = new VerifyRun.Check(null, 0, List.of());

    interface Containers {
        Instant now();
        Optional<Instant> finishedAt(String id);
        void start(String id);
        Integer awaitExit(String id, long seconds);
        void killQuietly(String id);
        List<String> tailOf(String id);
    }

    @FunctionalInterface
    interface Fetch {
        Answer fetch(int index, long deadline);
    }

    record Checks(String runId, int count, Fetch images, IntFunction<Optional<String>> create) {}
    record Exit(Integer code, boolean timedOut, long wallMillis) {}

    private final Containers containers;
    private final LongSupplier nanoTime;
    private final long deadline;

    DockerVerifyExecution(Containers containers, LongSupplier nanoTime, Duration limit) {
        this.containers = containers;
        this.nanoTime = nanoTime;
        this.deadline = nanoTime.getAsLong() + limit.toNanos();
    }

    VerifyRun runEach(Checks plan, String head, BooleanSupplier mayContinue) {
        List<VerifyRun.Check> checks = new ArrayList<>();
        for (int index = 0; index < plan.count() && mayContinue.getAsBoolean(); index++) {
            // Fetch first so container creation cannot pull with the deployment's login.
            Answer image = plan.images().fetch(index, deadline);
            Optional<String> id = image == Answer.HERE ? plan.create().apply(index) : Optional.empty();
            if (id.isEmpty()) {
                checks.add(NEVER_RAN);
                LOG.log(System.Logger.Level.WARNING, "verify check " + index + " of " + plan.runId() + " has no container; its image: " + image);
                VerifyRun ended = new VerifyRun(head, VerifyRun.Prepare.PREPARED, checks, image == Answer.OUT_OF_TIME);
                return image == Answer.UNAVAILABLE ? ended.withImageUnavailable() : ended;
            }
            if (!mayContinue.getAsBoolean()) break;
            Exit exit = runCheck(id.orElseThrow());
            checks.add(new VerifyRun.Check(exit.timedOut() ? null : exit.code(), exit.wallMillis(), containers.tailOf(id.orElseThrow())));
            if (exit.timedOut()) return new VerifyRun(head, VerifyRun.Prepare.PREPARED, checks, true);
            if (exit.code() == null || exit.code() != 0) break;
        }
        return new VerifyRun(head, VerifyRun.Prepare.PREPARED, checks, false);
    }

    private Exit runCheck(String id) {
        long remaining = deadline - nanoTime.getAsLong();
        Instant start = containers.now();
        Exit exit = runToExit(id);
        if (!exit.timedOut() || exit.code() == null || exit.code() == 0) return exit;

        // A rounded wait can deliver a failure after the deadline even though Docker finished in time.
        // Keep the observed failure unless Docker confirms it was late.
        Optional<Instant> finished = containers.finishedAt(id);
        if (finished.isEmpty() || finished.get().isBefore(start)) {
            return new Exit(exit.code(), false, exit.wallMillis());
        }
        Duration elapsed = Duration.between(start, finished.get());
        if (elapsed.compareTo(Duration.ofNanos(remaining)) >= 0) return exit;
        return new Exit(exit.code(), false, elapsed.toMillis());
    }

    Exit runToExit(String id) {
        long started = nanoTime.getAsLong();
        if (deadline - started <= 0) return new Exit(null, true, 0);
        try { containers.start(id); }
        catch (NotModifiedException alreadyStarted) { /* a second observer */ }
        catch (RuntimeException notStarted) {
            LOG.log(System.Logger.Level.WARNING, "verify container " + id + " could not start", notStarted);
            return new Exit(null, false, 0);
        }
        long afterStart = nanoTime.getAsLong();
        long remaining = deadline - afterStart;
        if (remaining <= 0) return stop(id, started, afterStart);
        Integer code;
        try {
            // Docker waits in whole seconds. Check the deadline again after the rounded wait.
            long seconds = 1 + (remaining - 1) / 1_000_000_000L;
            code = containers.awaitExit(id, seconds);
        } catch (RuntimeException notFinished) {
            return stop(id, started, nanoTime.getAsLong());
        }
        long finished = nanoTime.getAsLong();
        boolean timedOut = deadline - finished <= 0;
        return new Exit(code, timedOut, Duration.ofNanos(finished - started).toMillis());
    }

    private Exit stop(String id, long started, long stopped) {
        containers.killQuietly(id);
        return new Exit(null, deadline - stopped <= 0, Duration.ofNanos(stopped - started).toMillis());
    }
}
