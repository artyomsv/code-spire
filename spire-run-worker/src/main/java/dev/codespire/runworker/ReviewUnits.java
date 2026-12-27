package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunReviewArtifact;
import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.RunUnitSpec;

/** What makes a built unit a harness review's. A fork's review is this and {@link UntrustedReviewUnits}. */
final class ReviewUnits {

    private ReviewUnits() {
    }

    /**
     * A harness review run's unit (harness reviews, step 4): the read-only topology; the answer's artifact cap for the
     * publisher and for the agent's entrypoint, which would otherwise cut the answer at 32 KiB (step 5); the target
     * branch under refs/spire-base for the agent's diff, the agent having no remote; {@link ReviewUnitInputs}.
     */
    static RunUnitSpec shaped(RunUnitSpec unit, RunCommand.ExecuteReviewRun review, int cloneDepth) {
        String cap = Integer.toString(RunReviewArtifact.MAX_TEXT_BYTES);
        // The dispatch refuses a review with no target branch; a blank one would reach CloneMain, which ignores it.
        ContainerSpec init = RunUnitBuilder.withVariable(unit.init(), RunUnitBuilder.FETCH_BRANCH,
                review.execution().protectedBranch());
        return ForgeFetchHost.added(ReviewUnitInputs.withInputs(unit
                .withInit(cloneDepth > 0 ? RunUnitBuilder.withVariable(init, RunUnitBuilder.CLONE_DEPTH,
                        Integer.toString(cloneDepth)) : init)
                .withAgent(RunUnitBuilder.withVariable(unit.agent(), PublisherEnvironments.ARTIFACT_MAX_BYTES, cap))
                .withPublisher(PublisherEnvironments.readOnly(unit.publisher(),
                        RunReviewArtifact.MAX_TEXT_BYTES)), review.inputs()),
                review.execution().remoteUri());
    }
}
