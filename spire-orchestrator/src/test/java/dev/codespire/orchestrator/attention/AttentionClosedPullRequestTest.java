package dev.codespire.orchestrator.attention;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A review of a merged or closed pull request cannot be run again, so the bell does not ask for it. */
@QuarkusTest
@TestSecurity(user = "test-admin", roles = {"spire-viewer", "spire-admin"})
class AttentionClosedPullRequestTest extends AttentionQueriesFixture {

    private static final String REVIEW = "TEST-r1";

    private void review(String status, boolean degraded) {
        insertLlmProvider(TestLlmProvider.enabledDefault("TEST-llm"));
        insertScmProvider("TEST-scm", "acct-1", "test-bot");
        sql("INSERT INTO review_status (review_id, workspace, slug, pr_id, status, pr_state, degraded, created_at,"
                + " updated_at) VALUES ('" + REVIEW + "', 'TEST-WS', 'TEST-REPO', 1, '" + status + "', 'OPEN', " + degraded
                + ", now(), now())");
    }

    /** The close moves updated_at, which would bring a dismissed row back. */
    private void close(String state) {
        sql("UPDATE review_status SET pr_state = '" + state + "', updated_at = now() WHERE review_id = '" + REVIEW + "'");
    }

    @ParameterizedTest
    @ValueSource(strings = {"MERGED", "CLOSED"})
    void aFailedReviewOnAClosedPrIsNotReported(String state) {
        review("failed", false);
        assertTrue(codes().contains("REVIEW_FAILED"), codes().toString());
        close(state);
        assertFalse(codes().contains("REVIEW_FAILED"), codes().toString());
    }

    @Test
    void aDegradedReviewOnAClosedPrIsNotReported() {
        review("completed", true);
        assertTrue(codes().contains("REVIEW_DEGRADED"), codes().toString());
        close("MERGED");
        assertFalse(codes().contains("REVIEW_DEGRADED"), codes().toString());
    }
}
