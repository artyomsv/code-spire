package dev.codespire.orchestrator.factory;

import dev.codespire.contract.event.RunFailureFacts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the run page is told of a failure, and that nothing in it is a guess. */
class RunFailureTest {

    private static final RunFailureFacts FACTS =
            new RunFailureFacts("TEST_code", "TEST message", "TEST-session", "TEST-request", null);

    private static RunFailure failure(String cause, String json, RunKind kind, String pushedRef) {
        return RunFailure.of(new RunFailure.Row(cause, json, kind, pushedRef));
    }

    @Test
    void thePartsAreReadBackFromTheColumn() {
        RunFailure failure = failure("MODEL_UNAVAILABLE", RunFailure.toJson(FACTS), RunKind.BUILD, null);

        assertEquals(new RunFailure("MODEL_UNAVAILABLE", "The model provider returned an error or no answer", "TEST_code",
                "TEST message", "TEST-session", "TEST-request", null, true), failure);
    }

    /** A row from before the column, a worker that sent no facts, and a value nobody can read: the title is there. */
    @ParameterizedTest
    @ValueSource(strings = {"", "TEST not json", "null", "[]"})
    void aRowWithNoReadableFactsStillHasItsTitle(String json) {
        RunFailure failure = failure("AGENT_FAILED", json, RunKind.FIX, null);

        assertEquals("The agent stopped with an error", failure.title());
        assertNull(failure.message());
        assertNull(failure.pushed(), "an older row does not say it");
    }

    @Test
    void aFactOfANewerWorkerIsIgnored() {
        assertEquals("TEST_code", failure("AGENT_FAILED", "{\"code\":\"TEST_code\",\"TEST_new\":1}", RunKind.FIX, null)
                .reportedCode());
    }

    @Test
    void aRunThatDidNotFailHasNoFailure() {
        assertNull(failure(null, null, RunKind.BUILD, null));
        assertNull(RunFailure.toJson(null));
    }

    @ParameterizedTest
    @EnumSource(value = RunKind.class, names = {"BUILD", "FIX"}, mode = EnumSource.Mode.EXCLUDE)
    void aReadOnlyKindNeverPushed(RunKind kind) {
        assertEquals(false, failure("AGENT_FAILED", null, kind, null).pushed());
    }

    @ParameterizedTest
    @ValueSource(strings = {"SALVAGE_FAILED", "SANDBOX_LOST", "WORKER_FAILED", "DISPATCH_UNCERTAIN", "AGENT_FAILED"})
    void aCauseThatDoesNotSettleThePushLeavesItUnknown(String cause) {
        assertNull(failure(cause, null, RunKind.BUILD, null).pushed());
    }

    @ParameterizedTest
    @ValueSource(strings = {"IMAGE_UNAVAILABLE", "RUNTIME_UNAVAILABLE", "CLONE_FAILED", "DISPATCH_FAILED"})
    void aCauseFromBeforeTheAgentPushedNothing(String cause) {
        RunFailure failure = failure(cause, null, RunKind.BUILD, null);

        assertEquals(false, failure.pushed());
        assertEquals(false, failure.agentMayHaveSpent());
    }

    @Test
    void theWorkersWordAndTheRowsRefDecideFirst() {
        String saidNo = RunFailure.toJson(FACTS.withPushed(false));

        assertEquals(false, failure("AGENT_FAILED", saidNo, RunKind.FIX, null).pushed());
        assertTrue(failure("AGENT_FAILED", RunFailure.toJson(FACTS.withPushed(true)), RunKind.FIX, null).pushed());
        assertTrue(failure("AGENT_FAILED", saidNo, RunKind.FIX, "refs/heads/spire/TEST").pushed());
    }
}
