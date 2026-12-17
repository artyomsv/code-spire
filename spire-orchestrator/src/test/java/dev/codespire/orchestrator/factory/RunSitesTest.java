package dev.codespire.orchestrator.factory;

import dev.codespire.contract.event.RunResult;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static dev.codespire.contract.event.RunResult.EgressAttempt.MODEL;
import static dev.codespire.contract.event.RunResult.EgressAttempt.WEB;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.is;

/** The sites a run asked for, as its page reads them (V148). */
@QuarkusTest
@TestSecurity(user = "TEST-viewer", roles = "spire-viewer")
class RunSitesTest {

    @Inject
    FactoryRunProjection projection;

    private String runWith(List<RunResult.EgressAttempt> seen) {
        String runId = "run::github:TEST-acme/app:sites-" + UUID.randomUUID() + ":1";
        projection.queued(new FactoryRunProjection.QueuedRun(runId, "codex", "TEST-model", "main",
                "abc1234", "spire/x", "spire-bot", null), null, null);
        projection.apply(new RunResult.RunFinished(runId, "refs/heads/spire/x", List.of(), List.of(), null, false, seen));
        return runId;
    }

    /** One host may be opened on the model's way and refused on the agent's: both rows stay. */
    @Test
    void eachSiteSaysWhoAskedAndWhatHappened() {
        String runId = runWith(List.of(
                new RunResult.EgressAttempt("api.example.test", 443, true),
                new RunResult.EgressAttempt("api.example.test", 443, false, false, WEB),
                new RunResult.EgressAttempt("registry.example.test", 443, true, false, WEB),
                new RunResult.EgressAttempt("intranet.example.test", 443, true, true, WEB)));

        given().get("/api/runs/" + runId + "/sites").then().statusCode(200)
                .body("sites.host", contains("api.example.test", "intranet.example.test", "registry.example.test", "api.example.test"),
                        "sites.outcome", contains("refused", "unreached", "opened", "opened"),
                        "sites.source", contains(WEB, WEB, WEB, MODEL), "cut", is(false));
    }

    @Test
    void aFullLogSaysThatItMayBeCutWhoeverAsked() {
        String runId = runWith(IntStream.range(0, RunSitesResource.KEPT_PER_PROXY)
                .mapToObj(i -> new RunResult.EgressAttempt("h" + i + ".example.test", 443, true, false, i < 3 ? MODEL : WEB)).toList());

        given().get("/api/runs/" + runId + "/sites").then().statusCode(200).body("cut", is(true));
    }

    @Test
    void anUnknownRunIsNotFound() {
        given().get("/api/runs/run::github:TEST-acme/app:no-such-run:1/sites").then().statusCode(404);
    }
}
