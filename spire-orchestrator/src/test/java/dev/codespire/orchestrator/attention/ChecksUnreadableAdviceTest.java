package dev.codespire.orchestrator.attention;

import dev.codespire.orchestrator.review.checks.ChecksReader;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the bell tells the operator to do about checks that could not be read (review of PR artyomsv/code-spire#544). */
class ChecksUnreadableAdviceTest {

    @Test
    void aRefusedReadAsksForThePermissions() {
        for (String refusal : List.of("HTTP 403", "HTTP 404")) {
            assertTrue(ChecksUnreadableAttentionRows.adviceFor(refusal).contains("Checks: read"), refusal);
        }
    }

    /** More permissions do not help a token that is expired or revoked. */
    @Test
    void aTokenTheForgeDoesNotAcceptIsReplaced() {
        assertTrue(ChecksUnreadableAttentionRows.adviceFor("HTTP 401").contains("Replace it under Settings → Accounts"));
    }

    /** The forge is fine: the wait ends only when somebody picks an account. */
    @Test
    void aMissingAccountAsksForOne() {
        assertTrue(ChecksUnreadableAttentionRows.adviceFor(ChecksReader.NO_READER).contains("enabled Reviewer account"));
    }

    @Test
    void aFaultDoesNotSendTheOperatorToChangeAToken() {
        for (String fault : List.of("HTTP 502", "rate limited, HTTP 403", "GraphQL RESOURCE_LIMITS_EXCEEDED", "IllegalStateException")) {
            assertFalse(ChecksUnreadableAttentionRows.adviceFor(fault).contains("Checks: read"), fault);
        }
    }
}
