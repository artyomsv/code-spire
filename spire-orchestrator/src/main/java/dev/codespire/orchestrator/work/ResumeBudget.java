package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkItemLifecycle.EntryMode;
import dev.codespire.contract.work.WorkPolicyLimits;
import dev.codespire.contract.work.WorkProgress;
import dev.codespire.contract.work.WorkSteps;

/** The same minimum and refusal for the preview and a command rechecking its choice. */
public record ResumeBudget(long spent, long maxRunsPerItem, long remaining) {
    public record Cost(int immediate, Integer minimum, boolean shortfall) {
        String refusal() {
            return shortfall ? "maxRunsPerItem" : null;
        }
    }

    static ResumeBudget of(WorkProgress progress, WorkPolicyLimits limits) {
        long maximum = limits.maxRunsPerItem();
        return new ResumeBudget(progress.runs(), maximum, Math.max(0, maximum - progress.runs()));
    }

    Cost continuing(String phase, WorkSteps steps, EntryMode mode, long repairsLeft) {
        return switch (phase) {
            case "land", "review" -> new Cost(0, 0, false);
            case "build" -> {
                if (mode.fixesPullRequest()) yield new Cost(1, 1, repairsLeft == 0);
                if (steps == null) yield cost(1, 1);
                // Empty results completed a step too. Their bundle affects the start head only.
                yield steps.done() ? unknown() : cost(1, steps.total() - steps.index());
            }
            default -> unknown();
        };
    }

    Cost rebuilding(int planSize) {
        return planSize > 0 ? cost(0, planSize) : unknown();
    }

    Cost unknown() {
        return new Cost(0, null, false);
    }

    private Cost cost(int immediate, int minimum) {
        return new Cost(immediate, minimum, minimum > remaining);
    }
}
