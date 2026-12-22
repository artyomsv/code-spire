package dev.codespire.runworker;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/**
 * Which running checks this worker removed for the next user of their build. The exit code of such a check can be the
 * kill's and says nothing of the code. A removal that the runtime refused killed nothing, so the check's own answer
 * counts.
 */
final class CheckRemovals {

    /** Longer than one removal takes. A check that waits longer cannot tell a kill from its own end. */
    private static final Duration ANSWER_LIMIT = Duration.ofSeconds(30);

    /** Whether one of the removals of an attempt succeeded; complete when all that began have answered. */
    private final Map<UUID, CompletableFuture<Boolean>> removals = new ConcurrentHashMap<>();

    /** Runs one removal of a running check. Known from its start: the check can see its end before the removal returns. */
    boolean during(UUID attempt, BooleanSupplier removal) {
        CompletableFuture<Boolean> answer = new CompletableFuture<>();
        removals.merge(attempt, answer, (earlier, own) -> earlier.thenCombine(own, Boolean::logicalOr));
        boolean isRemoved = false;
        try {
            isRemoved = removal.getAsBoolean();
            return isRemoved;
        } finally {
            answer.complete(isRemoved);
        }
    }

    /** Asked by the check's own thread after its end; waits for a removal that is under way. */
    boolean ended(UUID attempt) {
        CompletableFuture<Boolean> answer = removals.get(attempt);
        if (answer == null) {
            return false;
        }
        try {
            return answer.get(ANSWER_LIMIT.toSeconds(), TimeUnit.SECONDS);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            return true;
        } catch (ExecutionException | TimeoutException unknown) {
            return true;
        }
    }

    /** The check is over, or its remover gave up: what the check answers from here is its own. */
    void forget(UUID attempt) {
        removals.remove(attempt);
    }
}
