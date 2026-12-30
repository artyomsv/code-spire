package dev.codespire.orchestrator.policy;

import dev.codespire.contract.event.RunFailureCause;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class RunFailurePolicyTest {
    @ParameterizedTest
    @EnumSource(RunFailureCause.class)
    void onlyListedCausesQualify(RunFailureCause cause) {
        var allowed = Set.of("MODEL_UNAVAILABLE", "ARTIFACT_MISSING", "SALVAGE_FAILED", "SANDBOX_LOST",
                "RUNTIME_UNAVAILABLE", "IMAGE_UNAVAILABLE", "CLONE_FAILED", "WORKER_FAILED");
        assertEquals(new RunFailurePolicy.Outcome(cause, allowed.contains(cause.name())), RunFailurePolicy.classify(cause.name()));
    }

    @ParameterizedTest
    @CsvSource({"'  Out_Of_Memory  ',SANDBOX_LOST,false", "EVICTED,SANDBOX_LOST,true",
            "SANDBOX_UNREACHABLE,SANDBOX_LOST,true", "provider_error,MODEL_UNAVAILABLE,true",
            "NO_MODEL_RESPONSE,MODEL_UNAVAILABLE,true", "HARNESS_EXIT_NONZERO,AGENT_FAILED,false",
            "PUBLISHER_FAILED,WORKER_FAILED,true", "REMOTE_HEAD_UNCHANGED,WORKER_FAILED,true",
            "VERIFY_PREPARE_FAILED,CLONE_FAILED,true", "PUSH_FAILED,PUSH_TRANSPORT_FAILED,false"})
    void normalizesAliasesButExcludesMemoryExhaustion(String raw, RunFailureCause cause, boolean eligible) {
        assertEquals(new RunFailurePolicy.Outcome(cause, eligible), RunFailurePolicy.classify(raw));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  ", "TEST-unknown"})
    void unknownCausesStay(String raw) {
        assertEquals(new RunFailurePolicy.Outcome(RunFailureCause.UNCLASSIFIED, false), RunFailurePolicy.classify(raw));
    }

    @Test
    void buildsKeepTheirOwnPolicy() {
        assertTrue(RunFailureCause.BLOCKED_EGRESS.isRetryable());
        assertFalse(RunFailureCause.ARTIFACT_MISSING.isRetryable());
        assertFalse(RunFailureCause.SALVAGE_FAILED.isRetryable());
    }
}
