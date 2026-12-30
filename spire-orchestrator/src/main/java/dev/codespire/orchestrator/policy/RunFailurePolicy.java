package dev.codespire.orchestrator.policy;

import dev.codespire.contract.event.RunFailureCause;
import java.util.EnumSet;
import java.util.Set;

/** Terminal run causes shared by review restart and generated drafts. Builds use RunFailureCause.isRetryable(). */
public final class RunFailurePolicy {
    private RunFailurePolicy() {}

    public record Outcome(RunFailureCause cause, boolean transientFailure) {}

    private static final Set<RunFailureCause> RUN_CAUSES = EnumSet.of(RunFailureCause.MODEL_UNAVAILABLE,
            RunFailureCause.ARTIFACT_MISSING, RunFailureCause.SALVAGE_FAILED, RunFailureCause.SANDBOX_LOST,
            RunFailureCause.RUNTIME_UNAVAILABLE, RunFailureCause.IMAGE_UNAVAILABLE, RunFailureCause.CLONE_FAILED,
            RunFailureCause.WORKER_FAILED);

    /** An alias of {@code SANDBOX_LOST} that repeats: a large change runs out of memory again, after a paid run. */
    private static final String OUT_OF_MEMORY = "OUT_OF_MEMORY";

    public static Outcome classify(String wireCause) {
        RunFailureCause cause = RunFailureCause.of(wireCause);
        boolean outOfMemory = wireCause != null && OUT_OF_MEMORY.equalsIgnoreCase(wireCause.strip());
        return new Outcome(cause, !outOfMemory && RUN_CAUSES.contains(cause));
    }
}
