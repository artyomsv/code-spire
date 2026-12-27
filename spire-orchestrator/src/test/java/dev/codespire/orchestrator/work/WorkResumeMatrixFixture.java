package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.event.DomainEvent;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.port.EventStore;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.lifecycle.InMemoryReviewLifecycle;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.pipeline.CommandsEmitter;
import dev.codespire.orchestrator.pipeline.DomainEventSink;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import io.quarkus.test.junit.QuarkusMock;
import jakarta.inject.Inject;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

abstract class WorkResumeMatrixFixture extends WorkDeliveredPlanFixture {
    static final String DELIVERED = "1".repeat(40);
    static final String HUMAN = "5".repeat(40);
    @Inject ReviewProjection reviews;
    @Inject EventStore events;
    @Inject DomainEventSink domain;
    @Inject WorkLandSweep landing;
    String review;
    final List<ActionCommand> sent = new ArrayList<>();

    @AfterEach @Override void cleanWork() throws Exception {
        if (review != null) {
            execute("DELETE FROM event_log WHERE stream_id=?", review);
            execute("DELETE FROM review_event WHERE review_id=?", review);
            execute("DELETE FROM review_status WHERE review_id=?", review);
        }
        super.cleanWork();
    }

    void continued(WorkItemEvent old, WorkItemEvent item, String head, boolean reviewNext, EventEnvelope prior) {
        String id = item.workItemId();
        assertEquals(old.draft(), item.draft());
        assertEquals(old.preparation(), item.preparation());
        assertEquals(old.steps(), item.steps());
        assertEquals(DELIVERED, item.steps().chainRun().orElseThrow().execution().head());
        assertEquals(old.control().branch(), item.control().branch());
        assertEquals(old.progress().execution().pullRequest(), item.progress().execution().pullRequest());
        if ("build".equals(old.phase())) {
            assertEquals(old.progress().execution(), item.progress().execution());
            assertNotEquals(old.progress().attemptId(), item.progress().attemptId());
            drainFix();
            assertEquals(head, last().execution().baseCommit());
            assertEquals(old.control().branch(), last().execution().branch());
            assertNull(last().execution().startFromRunId());
            assertTrue(last().execution().prompt().contains("TEST unresolved blocker"));
            return;
        }
        assertEquals(head, item.progress().execution().head());
        if (reviewNext) {
            assertEquals("review", item.phase());
            if (HUMAN.equals(head)) assertNull(item.progress().execution().verification());
            observer.advance(id);
            domain.on(prior);
            assertEquals(head, assertInstanceOf(ActionCommand.FetchDiff.class, sent.getFirst()).commit());
            assertEquals("review", store.load(id).phase());
        } else {
            assertEquals("land", item.phase());
            assertEquals("OPEN", item.gate().state());
            assertNotEquals(old.gate().id(), item.gate().id());
            assertEquals(head, item.gate().artifact());
        }
    }

    EventEnvelope posted(String id, boolean blocked) {
        var repo = sources.get(source).orElseThrow().repository();
        var run = runs.find(last().runId()).orElseThrow();
        review = ReviewIds.reviewId(repo, 901);
        reviews.claimRepository(review, repository, repo, 901);
        reviews.registerRunHeader(new ReviewProjection.RunHeader(review, 1, repo, 901, "TEST work", "TEST author",
                "900123", run.branch(), run.baseBranch(), DELIVERED,
                store.load(id).progress().execution().pullRequest().url(), "github"));
        reviews.setPrState(review, "OPEN");
        var completed = EventEnvelope.domain(review, 1, review, null, new DomainEvent.ReviewCompleted(DELIVERED, "TEST-summary"));
        events.append(review, 0, List.of(EventEnvelope.domain(review, 0, review, null,
                new DomainEvent.ReviewRequested(DELIVERED, "TEST")), completed));
        List<Finding> findings = blocked ? List.of(WorkReviewFixFixture.blocker("TEST unresolved blocker")) : List.of();
        var result = new ReviewResult(findings, "TEST review", ModelUsage.of("TEST-review-model", 1, 1), false, false);
        reviews.recordOutcome(review, result, ReviewProjection.STAGE_DONE);
        reviews.recordOpenFindings(review, result, List.of(), List.of());
        reviews.recordPosted(review, DELIVERED, "TEST-summary", null);
        domain.on(completed);
        QuarkusMock.installMockForType(new InMemoryReviewLifecycle(state -> {}).using(events), ReviewLifecycleService.class);
        QuarkusMock.installMockForType(new CommandsEmitter() {
            @Override public void emit(ActionCommand command) { sent.add(command); }
        }, CommandsEmitter.class);
        return completed;
    }

    void withoutLandReader() {
        QuarkusMock.installMockForType(new WorkLandReads() {
            @Override dev.codespire.contract.port.PullRequestLander.LandState readPullRequest(WorkItemEvent item, long number) {
                return null;
            }
        }, WorkLandReads.class);
    }

    void forgeAt(String id, String branch, String head) {
        forge.stubFor(get(urlPathMatching("/repos/" + scope + "/branches/.+"))
                .willReturn(okJson(mapper.createObjectNode().put("name", branch)
                        .set("commit", mapper.createObjectNode().put("sha", head)).toString())));
        stubHead();
        String pull = pulls() + "/901";
        String json = """
                {"number":901,"html_url":"https://forge.example.test/TEST-pull/901","state":"%s",
                 "merged":false,"merged_at":null,"mergeable":true,"mergeable_state":"clean","user":{"id":"TEST-bot"},
                 "head":{"ref":"%s","sha":"%s","repo":{"full_name":"%s"}},
                 "base":{"ref":"main","sha":"%s","repo":{"full_name":"%s"}}}
                """;
        forge.stubFor(get(urlPathEqualTo(pull)).willReturn(okJson(json.formatted("open", branch, head, scope, HEAD, scope))));
        forge.stubFor(patch(urlPathEqualTo(pull)).inScenario(id).whenScenarioStateIs("Started")
                .willSetStateTo("closed").willReturn(okJson("{}")));
        forge.stubFor(get(urlPathEqualTo(pull)).inScenario(id).whenScenarioStateIs("closed")
                .willReturn(okJson(json.formatted("closed", branch, head, scope, HEAD, scope))));
        forge.stubFor(post(urlEqualTo(pull + "/requested_reviewers"))
                .willReturn(aResponse().withStatus(201).withBody("{\"requested_reviewers\":[{\"login\":\"TEST-reviewer\"}]}")));
        String commit = "/repos/" + scope + "/commits/" + head;
        forge.stubFor(get(urlPathEqualTo(commit + "/status")).willReturn(okJson("{\"total_count\":0,\"statuses\":[]}")));
        forge.stubFor(get(urlPathEqualTo(commit + "/check-runs")).willReturn(okJson("{\"total_count\":0,\"check_runs\":[]}")));
    }
}
