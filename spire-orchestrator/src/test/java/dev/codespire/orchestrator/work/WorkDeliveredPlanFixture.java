package dev.codespire.orchestrator.work;

import dev.codespire.orchestrator.provider.ProviderInput;
import dev.codespire.orchestrator.repository.RepositoryInput;
import jakarta.inject.Inject;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

abstract class WorkDeliveredPlanFixture extends WorkStepsFixture {
    @Inject WorkItemControl control;
    @Inject WorkResumePreview previews;
    @Inject WorkReview observer;
    UUID reviewer;

    @Override @AfterEach void cleanWork() throws Exception {
        try { super.cleanWork(); }
        finally { if (reviewer != null) execute("DELETE FROM scm_provider WHERE id=?", reviewer); }
    }

    void installReviewer() {
        reviewer = UUID.fromString(providers.create(new ProviderInput("TEST-reviewer-" + UUID.randomUUID(), "github",
                forge.baseUrl(), "bearer", null, "TEST-secret", "TEST-reviewer", true, List.of(),
                "TEST-reviewer", null, "REVIEWER")).id());
        var repo = sources.get(source).orElseThrow().repository();
        repositories.update(repository, repositories.get(repository).orElseThrow().revision(),
                new RepositoryInput("github", forge.baseUrl(), repo.workspace(), repo.slug(), true, reviewer, account));
    }

    String pulls() { return "/repos/" + scope + "/pulls"; }

    void publish(String id, int number) {
        var attempt = store.load(id).progress().attemptId();
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(okJson("[]")));
        forge.stubFor(post(urlPathEqualTo(pulls())).willReturn(okJson("""
                {"number":%d,"html_url":"https://forge.example.test/TEST-pull/%d","draft":false}
                """.formatted(number, number))));
        delivery.advance(attempt);
        saga.on(new dev.codespire.contract.event.RunResult.RunFinished(last().runId(),
                "refs/heads/" + last().execution().branch(), List.of("TEST-task.txt"), List.of(),
                java.util.Map.of("INPUT", 1L), false, List.of()));
        delivery.advance(attempt);
        assertEquals(number, store.load(id).progress().execution().pullRequest().number());
    }
}
