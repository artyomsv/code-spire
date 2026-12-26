package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkAutomaticRetry.Change;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What this process already asked for an automatic try, so that a waiting item does not ask the tracker and the forge the
 * same thing every two minutes (artyomsv/code-spire#754). It decides nothing: the mark in the item's history does. A restart
 * forgets it. One entry of each kind for each item.
 */
@ApplicationScoped
class WorkAutomaticRetryMemory {
    static final Duration ASK_AGAIN_AFTER = Duration.ofMinutes(15);

    /** All that a try which could not start depends on: when one of these differs, it is asked again at once. */
    record Facts(int revision, Change change, String head, String base, String mergeState, long policyRevision) {}

    private record Missed(Facts facts, Instant at) {}

    /** The answers for one head and one base commit of now, by the base commit that was merged. */
    private record Moves(String head, String tip, Map<String, Boolean> touches) {}

    @Inject WorkClock clock;
    private final Map<String, Missed> missed = new ConcurrentHashMap<>();
    private final Map<String, Moves> moves = new ConcurrentHashMap<>();

    /** Whether a try with the same facts could not start in the last minutes. */
    boolean waits(String itemId, Facts facts) {
        Missed last = missed.get(itemId);
        return last != null && last.facts().equals(facts) && clock.now().isBefore(last.at().plus(ASK_AGAIN_AFTER));
    }

    void missed(String itemId, Facts facts) {
        Instant now = clock.now();
        missed.values().removeIf(old -> !now.isBefore(old.at().plus(ASK_AGAIN_AFTER)));
        missed.put(itemId, new Missed(facts, now));
    }

    void started(String itemId) {
        missed.remove(itemId);
        moves.remove(itemId);
    }

    /** Whether the base's move from {@code merged} touched the pull request, when that was read before. */
    Optional<Boolean> touched(String itemId, WorkBaseMove.Move move) {
        Moves known = moves.get(itemId);
        return known == null || !isOf(known, move) ? Optional.empty() : Optional.ofNullable(known.touches().get(move.merged()));
    }

    void touched(String itemId, WorkBaseMove.Move move, boolean isTouched) {
        moves.compute(itemId, (id, known) -> known != null && isOf(known, move) ? known
                : new Moves(move.head(), move.tip(), new ConcurrentHashMap<>())).touches().put(move.merged(), isTouched);
    }

    private static boolean isOf(Moves known, WorkBaseMove.Move move) {
        return known.head().equals(move.head()) && known.tip().equals(move.tip());
    }
}
