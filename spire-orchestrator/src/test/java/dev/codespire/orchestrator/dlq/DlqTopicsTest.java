package dev.codespire.orchestrator.dlq;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Plain unit test (no Quarkus) — the type -> original-topic map must be deterministic. */
class DlqTopicsTest {
    @Test void postingProgressReturnsToTheScheduler() {
        assertEquals("cs.results", DlqTopics.forType("PostProgress"));
    }

    @org.junit.jupiter.api.Test
    void repositoryDeliveriesReplayWithTheirProvenance() {
        assertEquals("cs.repository-integration", DlqTopics.forType("RepositoryDelivery"));
    }

    /** Before these were mapped, each fell through to cs.commands, where nothing reads it (review of PR #168). */
    @Test void harnessRecordsReplayOntoTheirOwnTopics() {
        assertEquals("cs.harness-image-commands", DlqTopics.forType("Describe"));
        assertEquals("cs.harness-image-results", DlqTopics.forType("Described"));
        assertEquals("cs.harness-sign-in-commands", DlqTopics.forType("Start"));
        assertEquals("cs.harness-sign-in-commands", DlqTopics.forType("Cancel"));
        assertEquals("cs.harness-sign-in-results", DlqTopics.forType("Prompted"));
        assertEquals("cs.harness-sign-in-results", DlqTopics.forType("Completed"));
        assertEquals("cs.harness-sign-in-results", DlqTopics.forType("Failed"));
    }

    /** Review agents 2b: a separate agent's call replays onto its own lane, never behind the ordered commands. */
    @Test void agentCommandsDeadLetterToTheirLane() {
        assertEquals("cs.agent-reviews", DlqTopics.forType("GenerateAgentReview"));
    }

    /** Review agents 2b: the merge runs in the review worker on cs.commands; its events are results. */
    @Test void mergeGoesToCommands() {
        assertEquals("cs.commands", DlqTopics.forType("MergeFindings"));
        assertEquals("cs.results", DlqTopics.forType("AgentsPlanned"));
        assertEquals("cs.results", DlqTopics.forType("AgentReviewGenerated"));
        assertEquals("cs.results", DlqTopics.forType("FindingsMerged"));
    }

    /** Harness reviews, step 6: the review worker reads prepare and finish from cs.commands. */
    @Test void harnessReviewCommandsReplayOntoCommands() {
        assertEquals("cs.commands", DlqTopics.forType("PrepareHarnessReview"));
        assertEquals("cs.commands", DlqTopics.forType("FinishHarnessReview"));
    }

    /** Without these a dead-lettered worker result fell through to cs.commands, where nothing reads it. */
    @Test void harnessReviewResultsReplayOntoResults() {
        assertEquals("cs.results", DlqTopics.forType("HarnessReviewPrepared"));
        assertEquals("cs.results", DlqTopics.forType("HarnessReviewGenerated"));
        assertEquals("cs.results", DlqTopics.forType("HarnessReviewFailed"));
    }

    @Test void harnessReplyCommandsReplayOntoCommands() {
        assertEquals("cs.commands", DlqTopics.forType("PrepareHarnessReply"));
        assertEquals("cs.commands", DlqTopics.forType("PostHarnessReply"));
    }

    @Test void harnessReplyPreparedReplaysOntoResults() {
        assertEquals("cs.results", DlqTopics.forType("HarnessReplyPrepared"));
    }

    @Test void registrationReplaysOntoItsRegistryTopic() {
        assertEquals("cs.registry-integration", DlqTopics.forType("RepositoryRegistration"));
    }

    @Test
    void aRunRecordReplaysOntoTheFactorysOwnTopics() {
        // Falling through to cs.commands republished a token-bearing record onto a topic whose
        // consumer cannot read it — the run was never recovered and the credential was copied.
        assertEquals("cs.run-commands", DlqTopics.forType("ExecuteRun"));
        assertEquals("cs.run-results", DlqTopics.forType("RunStarted"));
        assertEquals("cs.run-results", DlqTopics.forType("RunFinished"));
        assertEquals("cs.run-results", DlqTopics.forType("RunFailed"));
        assertEquals("cs.run-results", DlqTopics.forType("RunPublicationParked"));
        assertEquals("cs.run-results", DlqTopics.forType("RunPublicationClaimed"));
        assertEquals("cs.run-results", DlqTopics.forType("RunCredentialObserved"));
        // M4: a verify rides the work topic, and its result its own topic, never the run results.
        assertEquals("cs.run-commands", DlqTopics.forType("VerifyWork"));
        assertEquals("cs.run-verifications", DlqTopics.forType("RunWorkVerified"));
    }

    /** A review run replays onto the review lane, never the build lane, and its answer onto the run results. */
    @Test
    void aReviewRunRecordReplaysOntoTheReviewLane() {
        assertEquals("cs.review-runs", DlqTopics.forType("ExecuteReviewRun"));
        assertEquals("cs.review-runs", DlqTopics.forType("ExecuteUntrustedReviewRun"),
                "a fork review run replays onto the review lane, never the build lane");
        assertEquals("cs.run-results", DlqTopics.forType("RunReviewArtifact"));
    }

    /**
     * Control replays where a listener is reading, which is no longer the work topic.
     *
     * <p>{@code CancelRun} moved when control moved. Replayed onto {@code cs.run-commands} it reaches
     * only the dispatcher, which cannot cancel anything from there — so an operator recovering a
     * dead-lettered cancel would have watched it be acknowledged and do nothing, which is the silent
     * no-op the control topic was created to remove, one topic along.
     *
     * <p>{@code SteerRun} was in no set at all and fell through to {@code cs.commands} — the review
     * worker's topic, whose deserializer cannot read it. That is the exact defect this class's own
     * javadoc records having been fixed once already.
     */
    @Test
    void controlReplaysOntoTheControlTopic() {
        assertEquals("cs.run-control", DlqTopics.forType("CancelRun"));
        assertEquals("cs.run-control", DlqTopics.forType("SteerRun"));
    }

    @Test
    void actionCommandTypeMapsToCommandsTopic() {
        assertEquals("cs.commands", DlqTopics.forType("AnswerFollowUp"));
    }

    @Test
    void resultEventTypeMapsToResultsTopic() {
        assertEquals("cs.results", DlqTopics.forType("DiffFetched"));
    }

    @Test
    void ingressEventTypeMapsToIntegrationTopic() {
        assertEquals("cs.integration", DlqTopics.forType("AuthorReplied"));
    }

    @Test
    void unknownTypeFallsBackToCommandsTopic() {
        assertEquals("cs.commands", DlqTopics.forType(""));
    }
}
