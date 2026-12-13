package dev.codespire.orchestrator.attention;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the bell tells the operator to do about checks that could not be read (review of PR artyomsv/code-spire#544). */
class ChecksUnreadableAdviceTest {

    @Test
    void aRefusedReadAsksForThePermissions() {
        for (String refusal : List.of("HTTP 401", "HTTP 403", "HTTP 404")) {
            assertTrue(ChecksUnreadableAttentionRows.adviceFor(refusal).contains("Checks: read"), refusal);
        }
    }

    @Test
    void aFaultDoesNotSendTheOperatorToChangeAToken() {
        for (String fault : List.of("HTTP 502", "rate limited, HTTP 403", "GraphQL RESOURCE_LIMITS_EXCEEDED", "IllegalStateException")) {
            assertFalse(ChecksUnreadableAttentionRows.adviceFor(fault).contains("Checks: read"), fault);
        }
    }
}
