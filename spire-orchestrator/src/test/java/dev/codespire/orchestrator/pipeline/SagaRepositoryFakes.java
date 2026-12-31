package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.review.ReviewDepth;
import dev.codespire.orchestrator.attention.LabelFailures;
import dev.codespire.orchestrator.repository.AgentFailurePolicy;
import dev.codespire.orchestrator.review.agents.ReviewAgentSettings;
import dev.codespire.orchestrator.repository.BlockApprovalAt;
import dev.codespire.orchestrator.repository.RepositoryRegistry;
import dev.codespire.orchestrator.review.checks.ChecksWaitStore;
import dev.codespire.orchestrator.review.restart.FailureOutlook;
import dev.codespire.orchestrator.review.restart.ReviewRestart;
import dev.codespire.orchestrator.review.restart.ReviewRestarts;
import dev.codespire.orchestrator.settings.ReviewMaxAgents;
import dev.codespire.orchestrator.settings.ReviewMaxAgentsFixture;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Shared hand-written fakes for saga tests whose path posts a review: each real one opens a database. Every method the
 * ReviewGenerated and CommentsPosted paths reach is overridden on purpose.
 */
final class SagaRepositoryFakes {

    private SagaRepositoryFakes() {
    }

    /** A known repository where the reviewer may approve, blocking at BLOCKER, with verdict labels off. */
    static RepositoryRegistry approvingRepository() {
        return new RepositoryRegistry() {
            @Override
            public Optional<Boolean> reviewerMayApprove(UUID id) {
                return Optional.of(true);
            }

            @Override
            public Optional<BlockApprovalAt> blockApprovalAt(UUID id) {
                return Optional.of(BlockApprovalAt.BLOCKER);
            }

            @Override
            public Optional<Boolean> verdictLabels(UUID id) {
                return Optional.of(false);
            }

            // Round-aware re-review: read once a test's runs fake knows a round; the default threshold.
            @Override
            public Optional<dev.codespire.orchestrator.repository.SeverityLadder> ladderOf(UUID id) {
                return Optional.of(new dev.codespire.orchestrator.repository.SeverityLadder(3, 0, false));
            }
        };
    }

    /** No review started on the check timeout (V121): the decision reads this for every generated review. */
    static ChecksWaitStore noUnfinishedChecks() {
        return heldOn("TEST-no-such-commit", new ChecksWaitStore.Hold(1, null));
    }

    /** {@code hold}'s run of {@code commit} started before its checks finished, so it must not approve. */
    static ChecksWaitStore heldOn(String commit, ChecksWaitStore.Hold hold) {
        return new ChecksWaitStore() {
            @Override
            public Optional<Hold> holdOn(String reviewId, String head) {
                return commit.equals(head) ? Optional.of(hold) : Optional.empty();
            }
        };
    }

    /** Automatic restart (V139) records every failure it is asked about in {@code asked} and schedules none. */
    static ReviewRestarts noRestarts(List<String> asked) {
        return restarts(asked, Optional.empty());
    }

    /** The real end of a failed run, over fake restarts. */
    static TerminalFailures terminalFailures(ReviewRestarts restarts) {
        TerminalFailures failures = new TerminalFailures();
        failures.restarts = restarts;
        return failures;
    }

    /** As {@link #noRestarts}, answering {@code scheduled} for every failure. */
    static ReviewRestarts restarts(List<String> asked, Optional<ReviewRestart> scheduled) {
        return new ReviewRestarts() {
            @Override
            public Optional<ReviewRestart> schedule(String reviewId, String commit, java.time.Duration atLeast,
                                                    FailureOutlook outlook) {
                asked.add(commit);
                return scheduled;
            }

            @Override
            public boolean cancel(String reviewId) {
                asked.add("cancel");
                return scheduled.isPresent();
            }

            @Override
            public void forget(String reviewId) {
                asked.add("forget");
            }
        };
    }

    /** Every CommentsPosted and ci-failed label report writes its label outcome; this one writes none. */
    static LabelFailures silentLabelFailures() {
        return new LabelFailures() {
            @Override
            public void record(String reviewId, String commit, String reason) {
            }

            @Override
            public void recordForRun(Run run, String reason) {
            }
        };
    }

    /**
     * Max repository agents per review, fixed at {@code value}: every GenerateReview reads it (review agents increment
     * 2), and the real one opens a database.
     */
    static ReviewMaxAgents maxAgents(int value) {
        return ReviewMaxAgentsFixture.fixed(value);
    }

    /**
     * The repository's review depth and agent failure policy (V130), fixed: every GenerateReview reads the depth and
     * every fan-out the policy (review agents increment 2b), and the real one opens a database.
     */
    static ReviewAgentSettings agentSettings(ReviewDepth depth, AgentFailurePolicy onFailure) {
        return new ReviewAgentSettings() {
            @Override
            public Shape of(UUID repositoryId) {
                return new Shape(depth, onFailure);
            }
        };
    }

    /** Economy, posting what finished: a repository that sets nothing. */
    static ReviewAgentSettings defaultAgentSettings() {
        return agentSettings(ReviewDepth.DEFAULT, AgentFailurePolicy.DEFAULT);
    }
}
