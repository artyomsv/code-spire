package dev.codespire.orchestrator.factory;

import dev.codespire.contract.event.RunFailureFacts;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.review.ReviewRunBinding;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import javax.sql.DataSource;
import java.util.List;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the run page and the review page read of a run that failed, from real rows. */
@QuarkusTest
@TestSecurity(user = "op", roles = "spire-admin")
class RunFailureDetailTest {

    private static final String REVIEW = "review::TEST-failure/app#42";

    @Inject
    FactoryRunProjection runs;

    @Inject
    DataSource dataSource;

    @AfterEach
    void removeOwnedRows() throws Exception {
        try (var connection = dataSource.getConnection(); var statement = connection.prepareStatement(
                "DELETE FROM factory_run WHERE workspace = 'TEST-failure'")) {
            statement.executeUpdate();
        }
    }

    @Test
    void theDetailEndpointSaysAFailureInWordsAndInParts() {
        String runId = queue();
        runs.apply(new RunResult.RunFailed(runId, "NO_MODEL_RESPONSE", "exit 1, no output; TEST-joined", true, null, List.of())
                .withFacts(new RunFailureFacts("TEST_restricted", "TEST refused. See https://TEST.example.invalid/billing.",
                        "TEST-session", "TEST-request", false)));

        given().get("/api/runs/{runId}", runId).then().statusCode(200)
                .body("status", equalTo("failed"))
                .body("failureCause", equalTo("MODEL_UNAVAILABLE"))
                .body("failureDetail", equalTo("exit 1, no output; TEST-joined"))
                .body("failure.code", equalTo("MODEL_UNAVAILABLE"))
                .body("failure.title", equalTo("The model provider returned an error or no answer"))
                .body("failure.reportedCode", equalTo("TEST_restricted"))
                .body("failure.message", equalTo("TEST refused. See https://TEST.example.invalid/billing."))
                .body("failure.sessionId", equalTo("TEST-session"))
                .body("failure.requestId", equalTo("TEST-request"))
                .body("failure.pushed", equalTo(false))
                .body("failure.agentMayHaveSpent", equalTo(true));
    }

    @ParameterizedTest
    @EnumSource(value = ReviewRunBinding.Kind.class, names = {"REVIEW", "RECONCILE"})
    void aReviewSafetyRefusalKeepsItsOwnCauseAndTitle(ReviewRunBinding.Kind kind) {
        String runId = queueReview(kind);
        runs.apply(new RunResult.RunFailed(runId, "PROMPT_SAFETY_REFUSED", "exit 1", false, null, List.of())
                .withFacts(new RunFailureFacts(null, "TEST refusal", null, null, false)));

        given().get("/api/runs/{runId}", runId).then().statusCode(200)
                .body("status", equalTo("failed"))
                .body("failureCause", equalTo("PROMPT_SAFETY_REFUSED"))
                .body("failureDetail", equalTo("exit 1"))
                .body("failure.code", equalTo("PROMPT_SAFETY_REFUSED"))
                .body("failure.title", equalTo("The vendor's safety filter rejected the review prompt"))
                .body("failure.reportedCode", nullValue())
                .body("failure.message", equalTo("TEST refusal"))
                .body("failure.agentMayHaveSpent", equalTo(true));
    }

    /** A worker from before the facts: the page has the title, the old line, and says that the push is not known. */
    @Test
    void aFailureWithNoFactsStillHasItsTitle() {
        String runId = queue();
        runs.apply(new RunResult.RunFailed(runId, "AGENT_FAILED", "exit 1", false, null, List.of()));

        given().get("/api/runs/{runId}", runId).then().statusCode(200)
                .body("failureDetail", equalTo("exit 1"))
                .body("failure.title", equalTo("The agent stopped with an error"))
                .body("failure.message", nullValue()).body("failure.pushed", nullValue());
    }

    /** The review page compares the run's round with the review's: a re-run keeps the commit, so only the round tells them apart. */
    @Test
    void aReviewRunNamesItsRoundAndAnotherRunNamesNone() {
        String review = queueReview(ReviewRunBinding.Kind.REVIEW);

        given().get("/api/runs/{runId}", review).then().statusCode(200).body("reviewRound", equalTo(1));
        given().get("/api/runs/{runId}", queue()).then().statusCode(200).body("reviewRound", nullValue());
    }

    /** A retried dispatch is a new try: the parts of the old failure go with its cause. */
    @Test
    void theFactsAreClearedWithTheCause() throws Exception {
        String runId = queue();
        runs.apply(new RunResult.RunFailed(runId, "DISPATCH_FAILED", "TEST", true, null, List.of())
                .withFacts(new RunFailureFacts("TEST_old", null, null, null, false)));

        runs.apply(new RunResult.RunStarted(runId, "TEST-unit"));

        assertNull(runs.find(runId).orElseThrow().failure());
        try (var connection = dataSource.getConnection(); var statement = connection.prepareStatement(
                "SELECT failure_facts FROM factory_run WHERE run_id = ?")) {
            statement.setString(1, runId);
            try (var row = statement.executeQuery()) {
                assertTrue(row.next());
                assertNull(row.getString(1));
            }
        }
    }

    /** Replies are runs of the same review too, and a long discussion must not push its review out of the page. */
    @Test
    void theNewestReviewRunIsFoundBehindAnyNumberOfReplies() {
        String review = queueReview(ReviewRunBinding.Kind.REVIEW);
        for (int reply = 0; reply < 21; reply++) {
            queueReview(ReviewRunBinding.Kind.FOLLOWUP);
        }

        given().queryParam("reviewId", REVIEW).queryParam("kind", "review,RECONCILE").queryParam("limit", 1)
                .get("/api/runs").then().statusCode(200)
                .body("total", equalTo(1)).body("items[0].runId", equalTo(review));
    }

    @Test
    void oneUnknownKindInAListIsRefused() {
        for (String kinds : List.of("REVIEW,TEST_KIND", "REVIEW,")) {
            given().queryParam("kind", kinds).get("/api/runs").then().statusCode(400).body(containsString("RECONCILE"));
        }
    }

    private String queue() {
        return queued(row("detail").asFixFor(REVIEW, "TEST-finding", "comment-" + UUID.randomUUID()));
    }

    private String queueReview(ReviewRunBinding.Kind kind) {
        return queued(row("review").asReviewFor(
                new ReviewRunBinding(REVIEW, kind, 42, "a".repeat(40), "TEST-slot-" + UUID.randomUUID(), 1)));
    }

    private static FactoryRunProjection.QueuedRun row(String subject) {
        return new FactoryRunProjection.QueuedRun("run::github:TEST-failure/app:" + subject + "-" + UUID.randomUUID() + ":1",
                "codex", "TEST-detail-model", "main", "a".repeat(40), "feature/test", "TEST-bot", null);
    }

    private String queued(FactoryRunProjection.QueuedRun row) {
        assertTrue(runs.queued(row, null, null));
        return row.runId();
    }
}
