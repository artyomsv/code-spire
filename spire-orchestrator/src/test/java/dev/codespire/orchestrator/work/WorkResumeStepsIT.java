package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.PullRequestLander.LandState;
import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPolicyLimits;
import dev.codespire.orchestrator.provider.ProviderInput;
import dev.codespire.orchestrator.repository.RepositoryInput;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** A generated four-step item has already spent its entire build allowance at publication. */
@QuarkusTest
@TestSecurity(user = "TEST-admin", roles = "spire-admin")
class WorkResumeStepsIT extends WorkStepsFixture {
    @Inject WorkItemControl control;
    @Inject WorkResumePreview previews;
    @Inject WorkReview observer;
    UUID reviewer;

    @Override @AfterEach void cleanWork() throws Exception {
        try { super.cleanWork(); }
        finally { if (reviewer != null) execute("DELETE FROM scm_provider WHERE id=?", reviewer); }
    }

    @Test void fourStepsNeverGoBackToPlanOnContinue() throws Exception {
        reviewer = UUID.fromString(providers.create(new ProviderInput("TEST-reviewer-" + UUID.randomUUID(), "github",
                forge.baseUrl(), "bearer", null, "TEST-secret", "TEST-reviewer", true, List.of(),
                "TEST-reviewer", null, "REVIEWER")).id());
        var repo = sources.get(source).orElseThrow().repository();
        repositories.update(repository, repositories.get(repository).orElseThrow().revision(),
                new RepositoryInput("github", forge.baseUrl(), repo.workspace(), repo.slug(), true, reviewer, account));
        relimit("autonomous", new WorkPolicyLimits(3600, 4, 20, 7200, 2_000_000, 40, Set.of("TEST-sensitive/**")));
        String id = building("autonomous", 286, 4);
        for (int step = 1; step <= 4; step++) passStep(id, Integer.toString(step).repeat(40), "TEST-step-" + step);
        var progress = store.load(id).progress();
        var pull = new PullRequestRef(901, "https://forge.example.test/TEST-pull/901", false);
        var delivered = progress.execution().delivered(pull);
        assertEquals(200, transitions.complete(id, new WorkItemTransitions.PhaseResult(
                progress.attemptId(), true, 0, 0, 0, true, delivered)).status());
        var before = store.load(id);
        assertEquals("review", before.phase());
        String branch = before.control().branch();
        String head = delivered.head();
        control.suspend(id, "scm", "TEST-takeover", "900123", head);
        forge.stubFor(get(urlPathMatching("/repos/" + scope + "/branches/.+"))
                .willReturn(okJson(mapper.createObjectNode().put("name", branch)
                        .set("commit", mapper.createObjectNode().put("sha", head)).toString())));
        stubHead();
        QuarkusMock.installMockForType(new WorkLandReads() {
            @Override LandState readPullRequest(WorkItemEvent item, long number) {
                assertEquals(901, number);
                return new LandState("open", false, null, null, head, branch, "main", HEAD, true, "clean", null);
            }
        }, WorkLandReads.class);
        String requested = "/repos/" + scope + "/pulls/901/requested_reviewers";
        forge.stubFor(post(urlEqualTo(requested)).willReturn(aResponse().withStatus(201).withBody("{}")));
        var preview = previews.preview(id);
        assertEquals(new ResumeBudget(4, 4, 0), preview.runs());
        var request = new WorkItemControl.ResumeRequest(ResumeOptions.Choice.CONTINUE, preview.revision(), preview.binding(), "TEST-ready");
        var result = control.resume(id, "TEST-admin", request);
        assertEquals(200, result.status(), result.reason());
        observer.advance(id);
        observer.advance(id);
        forge.verify(1, postRequestedFor(urlEqualTo(requested)));
        var after = store.load(id);
        assertEquals("review", after.phase());
        assertEquals("active", after.workflowStatus());
        assertEquals(before.generation(), after.generation());
        assertEquals(before.draft(), after.draft());
        assertEquals(before.steps(), after.steps());
        assertEquals(4, after.steps().index());
        assertEquals(delivered, after.progress().execution());
        assertEquals(4, after.progress().runs());
        assertEquals(4, heldCommands.size());
        assertEquals(1, milestones(id, "OPERATOR_RESUMED"));
    }
}
