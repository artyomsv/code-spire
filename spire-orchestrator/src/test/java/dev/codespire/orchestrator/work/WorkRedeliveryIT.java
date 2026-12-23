package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.RunResult;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-admin", roles = "spire-admin")
class WorkRedeliveryIT extends WorkStepsFixture {
    @Test void aRebuildCannotAdoptTheClosedPullRequest() throws Exception {
        capturePermits();
        String id = building("autonomous", 288, 1);
        passStep(id, "1".repeat(40), "TEST-step");
        UUID attempt = store.load(id).progress().attemptId();
        executeWith("""
                INSERT INTO work_restart_close(work_item_id,generation,revision,repository_id,review_id,pr_number,
                    target_digest,source_branch,target_branch,head,choice,binding,requested_by,note,state)
                VALUES (?,0,1,?,?,901,'TEST-digest','TEST-work','main',?,'START_OVER','TEST-binding','TEST-admin','x','applied')
                """, id, repository, "TEST-review-" + id, "b".repeat(40));
        String pulls = "/repos/" + scope + "/pulls";
        forge.stubFor(get(urlPathEqualTo(pulls)).willReturn(okJson("[]")));
        forge.stubFor(post(urlPathEqualTo(pulls)).willReturn(okJson("""
                {"number":901,"html_url":"https://forge.example.test/TEST-pull/901","draft":false}
                """)));
        delivery.advance(attempt);
        saga.on(new RunResult.RunFinished(last().runId(), "refs/heads/" + last().execution().branch(),
                List.of("TEST-task.txt"), List.of(), Map.of("INPUT", 1L), false, List.of()));
        delivery.advance(attempt);
        assertEquals("requested_pr_state_not_observed", store.load(id).reason());
        assertNull(store.load(id).progress().execution().pullRequest());
    }
}
