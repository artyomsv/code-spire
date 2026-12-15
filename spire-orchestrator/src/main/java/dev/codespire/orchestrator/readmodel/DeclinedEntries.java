package dev.codespire.orchestrator.readmodel;

import dev.codespire.orchestrator.readmodel.ReviewProjection.ReconciliationEntry;

import java.util.ArrayList;
import java.util.List;

/**
 * Puts one declined entry into a stored {@code reconciliation_json} (round-aware re-review, slice 3). Unlike a round's
 * merge, it touches one entry only: the entry at the same reconciliation key is replaced in place, unless it is already
 * declined (a second record of the same decline changes nothing), and with no such entry it is appended. Every other
 * entry, an open one included, is kept: a decline judges one finding, never the round's others.
 */
final class DeclinedEntries {

    private DeclinedEntries() {
    }

    /** {@code existing} with {@code entry} upserted by its reconciliation key; every other entry unchanged. */
    static List<ReconciliationEntry> with(List<ReconciliationEntry> existing, ReconciliationEntry entry) {
        String key = ReviewProjection.reconciliationKey(entry);
        List<ReconciliationEntry> out = new ArrayList<>(existing.size() + 1);
        boolean matched = false;
        for (ReconciliationEntry old : existing) {
            boolean same = key.equals(ReviewProjection.reconciliationKey(old));
            matched |= same;
            out.add(same && !old.declined() ? entry : old);
        }
        if (!matched) {
            out.add(entry);
        }
        return out;
    }
}
