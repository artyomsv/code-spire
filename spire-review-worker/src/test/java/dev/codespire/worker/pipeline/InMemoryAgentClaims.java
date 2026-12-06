package dev.codespire.worker.pipeline;

import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * {@link ReviewWorkerTest.InMemoryIdempotency} with the agent lane's leased claims, by the store's rules (review of PR
 * #502): a claim records the attempt that owns it; it is won when free, when its own attempt's lease passed, or by the
 * attempt right after a kept failure; an older attempt never takes it over and reads nothing. Every method the lane
 * reaches is overridden, because the real store opens a database.
 */
class InMemoryAgentClaims extends ReviewWorkerTest.InMemoryIdempotency {

    /** The attempt that owns each claim. */
    final Map<String, Integer> attempts = new HashMap<>();
    /** Unposted claims whose lease has passed, as time passing would. */
    private final Set<String> lapsed = new HashSet<>();
    /** Thrown by the next {@link #outcome} read, once: the store failing while a replay reads it. */
    RuntimeException readFailure;

    @Override
    public Leased claimLeased(Slot slot, Duration lease, int attempt) {
        String key = key(slot);
        String kept = slots.get(key);
        int owner = attempts.getOrDefault(key, 1);
        boolean ownLapsed = kept == null && lapsed.contains(key) && owner == attempt;
        boolean nextAfterFailure = kept != null && kept.startsWith(AgentClaims.FAILED_PREFIX) && owner + 1 == attempt;
        if (!slots.containsKey(key) || ownLapsed || nextAfterFailure) {
            slots.put(key, null);
            lapsed.remove(key);
            attempts.put(key, attempt);
            return new Leased.Won();
        }
        String outcome = outcome(slot, attempt);
        return outcome == null ? new Leased.Held() : new Leased.Posted(outcome);
    }

    @Override
    public String outcome(Slot slot, int attempt) {
        RuntimeException failure = readFailure;
        readFailure = null;
        if (failure != null) {
            throw failure;
        }
        String key = key(slot);
        return attempts.getOrDefault(key, 1) == attempt ? slots.get(key) : null;
    }

    @Override
    public void release(Slot slot, int attempt) {
        String key = key(slot);
        if (slots.containsKey(key) && slots.get(key) == null && attempts.getOrDefault(key, 1) == attempt) {
            slots.remove(key);
            attempts.remove(key);
        }
    }

    /** Every unposted claim's lease passes. */
    void lapseLeases() {
        slots.forEach((key, ref) -> {
            if (ref == null) {
                lapsed.add(key);
            }
        });
    }

    private static String key(Slot slot) {
        return slot.reviewId() + "|" + slot.commit() + "|" + slot.anchorKey();
    }
}
