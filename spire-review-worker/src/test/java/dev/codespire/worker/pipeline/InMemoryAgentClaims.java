package dev.codespire.worker.pipeline;

import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * {@link ReviewWorkerTest.InMemoryIdempotency} with the agent lane's leased claims, by the store's rules (review of PR
 * #502): a claim records the attempt that owns it; it is won when free or by the attempt right after a kept failure; its
 * own attempt's lapsed claim is settled as an unknown outcome, never won; an older attempt never takes it over. Every
 * method the lane reaches is overridden, because the real store opens a database.
 */
class InMemoryAgentClaims extends ReviewWorkerTest.InMemoryIdempotency {

    /** The attempt that owns each claim. */
    final Map<String, Integer> attempts = new HashMap<>();
    /** Unposted claims whose lease has passed, as time passing would. */
    private final Set<String> lapsed = new HashSet<>();
    /** Thrown by the next {@link #outcome} read, once: the store failing while a replay reads it. */
    RuntimeException readFailure;
    /** Set while the process is killed: its cleanup never runs. */
    boolean dead;
    /** How many of the next {@link #storeOwned} calls fail: the store's connection lost (issue #503). */
    int storeFailures;
    /** Whether each failing {@link #storeOwned} wrote first: its UPDATE committed before the connection was lost. */
    boolean commitsBeforeFailing;

    @Override
    public Leased claimLeased(Slot slot, Duration lease, int attempt) {
        String key = key(slot);
        String kept = slots.get(key);
        int owner = attempts.getOrDefault(key, 1);
        boolean nextAfterFailure = kept != null && kept.startsWith(AgentClaims.FAILED_PREFIX) && owner + 1 == attempt;
        if (slots.containsKey(key) && kept == null && lapsed.contains(key) && owner == attempt) {
            String settled = AgentClaims.encode(AgentClaims.unknownOutcome(attempt));
            slots.put(key, settled);
            lapsed.remove(key);
            return new Leased.Lapsed(settled);
        }
        if (!slots.containsKey(key) || nextAfterFailure) {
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

    /** The store's compare-and-set: only this attempt's own unposted claim is written (review of PR #502, H-4). */
    @Override
    public boolean storeOwned(Slot slot, int attempt, String postedRef) {
        String key = key(slot);
        boolean owned = slots.containsKey(key) && slots.get(key) == null && attempts.getOrDefault(key, 1) == attempt;
        if (storeFailures > 0) {
            storeFailures--;
            if (owned && commitsBeforeFailing) {
                slots.put(key, postedRef);
            }
            throw new IllegalStateException("TEST the store's connection was lost");
        }
        if (owned) {
            slots.put(key, postedRef);
        }
        return owned;
    }

    @Override
    public void release(Slot slot, int attempt) {
        String key = key(slot);
        if (!dead && slots.containsKey(key) && slots.get(key) == null && attempts.getOrDefault(key, 1) == attempt) {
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
