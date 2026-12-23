package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkItemEvent;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-admin", roles = "spire-admin")
class WorkResumeDeliveredIT extends WorkReviewFixFixture {
    @Inject WorkResumePreview previews;

    @Test
    void deliveredFixUsesTheHumanHeadAndHoldsRestarts() throws Exception {
        String id = delivered(61, "autonomous-two-runs");
        firstBatch(id);
        control.suspend(id, "scm", "TEST-takeover", "900123", MOVED);
        WorkItemEvent item = store.load(id);
        String branch = item.control().branch();
        stubBranch(branch, MOVED);
        stubBranch("main", BASE_NOW);
        String pull = pullJson("open", false, MOVED, "clean", null).replace("TEST-head", branch);
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(okJson(pull)));
        checks(MOVED, "success");
        WorkResumePreview.Preview preview = previews.preview(id);
        assertEquals(901, preview.targets().pullRequest().number());
        assertEquals(HEAD, preview.targets().recordedHead());
        assertEquals(BASE, preview.targets().preparedCommit());
        assertEquals(BASE_NOW, preview.targets().preparedBase().head());
        assertEquals(MOVED, preview.targets().pullRequestHead());
        assertNull(preview.targets().refusal());
        ResumeOptions.Option retry = preview.choices().getFirst();
        assertEquals(MOVED, retry.startHead());
        assertEquals(new ResumeBudget.Cost(1, 1, true), retry.builds());
        assertFalse(retry.refusals().contains("readmission_review_fix_pending"));
        assertTrue(preview.choices().getLast().refusals().contains("readmission_review_fix_pending"));
        assertEquals(item, store.load(id));
    }

    @Test
    void missingArtifactBlocksReuseAndComposedItemCannotRegenerate() throws Exception {
        String id = atLandGate();
        control.suspend(id, "scm", "TEST-takeover", "900123", HEAD);
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/issues/72")).willReturn(aResponse().withStatus(404)));
        WorkResumePreview.Preview preview = previews.preview(id);
        assertEquals(new ResumeBudget.Cost(0, 0, false), preview.choices().getFirst().builds());
        assertTrue(preview.choices().get(1).refusals().contains("artifacts_unavailable"));
        assertTrue(preview.choices().getLast().refusals().contains("regenerate_unavailable"));
    }

    private void stubBranch(String name, String sha) {
        forge.stubFor(get(urlPathMatching("/repos/" + scope + "/branches/" + ("main".equals(name) ? "main" : ".+")))
                .willReturn(okJson(mapper.createObjectNode().put("name", name)
                        .set("commit", mapper.createObjectNode().put("sha", sha)).toString())));
    }
}
