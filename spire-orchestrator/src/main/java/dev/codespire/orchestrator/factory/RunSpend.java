package dev.codespire.orchestrator.factory;

import java.util.Map;

/**
 * Priced subtotal in millicents, missing prices, and recorded tokens; a subtotal is not a total.
 *
 * @param listCost what a seat's tokens would have cost on an API key: null when no seat paid, unknown when any of its
 *                 lines has no list price. Never part of {@link #cost()}, which a work item's budget reads
 */
public record RunSpend(long priced, int unpricedLines, Map<String, Long> tokensByType, RunCost listCost) {

    public RunSpend {
        tokensByType = Map.copyOf(tokensByType);
    }

    public RunCost cost() {
        if (tokensByType.isEmpty()) return RunCost.unknown();
        return unpricedLines > 0 ? RunCost.unknown() : RunCost.of(priced);
    }
}
