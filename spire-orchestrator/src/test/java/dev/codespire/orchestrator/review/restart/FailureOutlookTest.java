package dev.codespire.orchestrator.review.restart;

import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Which failures restart: the allowlist of spec §5, one row for each cause and phase that exists today. */
class FailureOutlookTest {

    @ParameterizedTest
    @CsvSource({"fetch-diff,true,CAN_GO_AWAY", "generate,true,CAN_GO_AWAY", "harness-prepare,true,CAN_GO_AWAY",
            "generate,false,STAYS", "post-comments,true,STAYS", "post-refused,true,CAN_GO_AWAY",
            "post-refused,false,STAYS", "harness-finish,true,STAYS", "agents,true,STAYS",
            "TEST-new-phase,true,STAYS"})
    void aWorkersFailureIsJudgedByItsPhaseAndWhetherItWasTransient(String phase, boolean retryable, FailureOutlook expected) {
        assertEquals(expected, FailureOutlook.of(failure(phase, retryable, false)));
    }

    @Test
    void aRefusedReviewerCredentialStays() {
        assertEquals(FailureOutlook.STAYS, FailureOutlook.of(failure("fetch-diff", true, true)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"MODEL_UNAVAILABLE", "ARTIFACT_MISSING", "SALVAGE_FAILED", "SANDBOX_LOST",
            "RUNTIME_UNAVAILABLE", "IMAGE_UNAVAILABLE", "CLONE_FAILED", "WORKER_FAILED", " provider_error ", "EVICTED", "PUBLISHER_FAILED"})
    void theseRunCausesCanGoAway(String cause) {
        assertEquals(FailureOutlook.CAN_GO_AWAY, FailureOutlook.ofRunCause(cause));
    }

    /** OUT_OF_MEMORY reads as SANDBOX_LOST, but the same change needs the same memory again. */
    @ParameterizedTest
    @ValueSource(strings = {"OUT_OF_MEMORY", "  Out_Of_Memory  ", " ", "HARNESS_EXIT_NONZERO", "CREDENTIAL_REJECTED", "CREDENTIAL_RATE_LIMITED",
            "BLOCKED_EGRESS", "CANCELLED", "WALL_CLOCK", "BAD_COMMAND", "AGENT_FAILED", "TEST-unknown"})
    void theseRunCausesStay(String cause) {
        assertEquals(FailureOutlook.STAYS, FailureOutlook.ofRunCause(cause));
    }

    @Test
    void safetyRefusalsHaveTheirOwnReviewLimit() {
        assertEquals(FailureOutlook.PROMPT_SAFETY_REFUSED, FailureOutlook.ofRunCause("PROMPT_SAFETY_REFUSED"));
    }

    @Test
    void aMissingRunCauseStays() {
        assertEquals(FailureOutlook.STAYS, FailureOutlook.ofRunCause(null));
    }

    private static ReviewFailed failure(String phase, boolean retryable, boolean credentialRejected) {
        return new ReviewFailed("TEST-review", "TEST-head", phase, "TEST-error", retryable, 1, credentialRejected);
    }
}
