package dev.codespire.worker.pipeline;

import com.github.tomakehurst.wiremock.client.WireMock;
import dev.codespire.contract.event.IntegrationEvent;
import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.worker.adapters.WorkerScmClients;
import dev.codespire.contract.review.ReviewVerdict;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReviewTransportTest extends ReviewWorkerFixture {
    private com.github.tomakehurst.wiremock.WireMockServer server;
    private final String base = "/repos/sandbox/demo-repo/pulls/9/";
    private final String reviews = base + "reviews";
    private final String query = "?per_page=100&page=1";
    private final com.github.tomakehurst.wiremock.matching.RequestPatternBuilder writes =
            WireMock.postRequestedFor(WireMock.urlEqualTo(reviews));

    @Test
    void realReviewWritesShrinkAfterRefusalAndResumeOnlyWhenDue() throws Exception {
        server = new com.github.tomakehurst.wiremock.WireMockServer(
                com.github.tomakehurst.wiremock.core.WireMockConfiguration.options().dynamicPort());
        server.start();
        try {
            useAdapter(server);
            server.stubFor(WireMock.get(reviews + query).willReturn(WireMock.okJson("[]")));
            server.stubFor(WireMock.post(reviews).willReturn(WireMock.aResponse().withStatus(403)
                    .withHeader("Retry-After", "7200")
                    .withBody("You have exceeded a secondary rate limit for content creation. TEST-private")));
            diffText = NEW_FILE_DIFF;
            PostComments command = nativeCommand(List.of(finding("src/New.java", 1), finding("src/New.java", 2),
                    finding("src/New.java", 3)), ReviewVerdict.APPROVE, true).withRunToken("refused");
            at(START);
            worker.postComments(command);
            verifyWait(command);
            verifyAccepted(command);
        } finally {
            server.stop();
        }
    }

    @Test
    void rateLimitedThreadReadKeepsTheReceiptAndStopsLooking() {
        server = new com.github.tomakehurst.wiremock.WireMockServer(
                com.github.tomakehurst.wiremock.core.WireMockConfiguration.options().dynamicPort());
        server.start();
        try {
            useAdapter(server);
            server.stubFor(WireMock.get(reviews + query).willReturn(WireMock.okJson("[]")));
            server.stubFor(WireMock.post(reviews).willReturn(WireMock.okJson("{\"id\":98}")));
            server.stubFor(WireMock.get(base + "comments" + query).willReturn(WireMock.aResponse().withStatus(403)
                    .withHeader("Retry-After", "7200").withBody("secondary rate limit")));
            PostComments command = nativeCommand(List.of(finding("src/A.java", 2)), ReviewVerdict.APPROVE, true)
                    .withRunToken("limited-read");
            at(START);
            worker.postComments(command);
            ReviewFailed failed = assertInstanceOf(ReviewFailed.class, emitted.getLast());
            assertEquals(7200, failed.retryAfterSeconds());
            assertFalse(failed.contentCreationLimited());
            ReviewPart saved = new ReviewPart(worker.mapper, idempotency.parts(), ReviewPart.primary(command));
            assertEquals("98", saved.receipt.accepted.reviewRef());
            worker.postComments(command.withDispatchRevision(1));
            server.verify(1, WireMock.getRequestedFor(WireMock.urlEqualTo(reviews + query)));
            server.verify(1, writes);
        } finally {
            server.stop();
        }
    }

    @Test
    void aContentRefusalHonorsAnHttpDate() {
        server = new com.github.tomakehurst.wiremock.WireMockServer(
                com.github.tomakehurst.wiremock.core.WireMockConfiguration.options().dynamicPort());
        server.start();
        try {
            useAdapter(server);
            server.stubFor(WireMock.get(reviews + query).willReturn(WireMock.okJson("[]")));
            String date = java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME.format(
                    java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC).plusHours(2));
            server.stubFor(WireMock.post(reviews).willReturn(WireMock.aResponse().withStatus(403)
                    .withHeader("Retry-After", date).withBody("secondary rate limit for content creation")));
            PostComments post = nativeCommand(List.of(finding("src/A.java", 2)), ReviewVerdict.APPROVE, true)
                    .withRunToken("http-date");
            at(START);
            worker.postComments(post);
            ReviewFailed failure = assertInstanceOf(ReviewFailed.class, emitted.getLast());
            assertTrue(failure.contentCreationLimited());
            assertTrue(failure.retryAfterSeconds() > 7100);
            at(START.plusSeconds(7000));
            worker.postComments(post.withDispatchRevision(1));
            server.verify(1, writes);
        } finally {
            server.stop();
        }
    }

    private void useAdapter(com.github.tomakehurst.wiremock.WireMockServer server) {
        dev.codespire.scm.github.GitHubConfig config = new dev.codespire.scm.github.GitHubConfig(server.baseUrl(), "TEST-token", null);
        dev.codespire.scm.github.GitHubCommentSink adapter = new dev.codespire.scm.github.GitHubCommentSink(
                new dev.codespire.scm.github.GitHubClient(config, worker.mapper), "TEST-bot");
        WorkerScmClients original = worker.scm;
        worker.scm = new WorkerScmClients() {
            @Override public Clients forCommand(ActionCommand command) {
                return new Clients(original.forCommand(command).diff(), adapter);
            }
        };
    }

    private void verifyWait(PostComments command) throws Exception {
        ReviewFailed failure = assertInstanceOf(ReviewFailed.class, emitted.getLast());
        assertTrue(failure.contentCreationLimited() && failure.retryable());
        assertEquals(7200, failure.retryAfterSeconds());
        assertFalse(failure.error().contains("TEST-private"));
        restartPoster();
        at(START.plusSeconds(7199));
        worker.postComments(command);
        assertEquals(failure, emitted.getLast());
        worker.postComments(command.withDispatchRevision(1));
        IntegrationEvent.PostProgress early = assertInstanceOf(IntegrationEvent.PostProgress.class, emitted.getLast());
        assertTrue(early.contentCreationLimited());
        assertEquals(START.plusSeconds(7200), early.resumeAt());
        assertEquals(0, early.part());
        assertEquals(1, early.dispatchRevision());
        server.verify(1, writes);
        assertEquals(3, worker.mapper.readTree(server.findAll(writes).getFirst().getBody()).path("comments").size());

    }

    private void verifyAccepted(PostComments command) throws Exception {
        for (int i = 1; i <= 3; i++) {
            server.resetRequests();
            int id = 100 + i;
            server.stubFor(WireMock.post(reviews).willReturn(WireMock.okJson("{\"id\":" + id + "}")));
            server.stubFor(WireMock.get(base + "comments" + query).willReturn(WireMock.okJson("""
                    [{"id":%d,"pull_request_review_id":%d,"path":"src/New.java","line":%d,"side":"RIGHT"}]
                    """.formatted(i, id, i))));
            at(START.plusSeconds(7200 + (i - 1) * 60));
            worker.postComments(command.withDispatchRevision(i + 1));
            server.verify(1, writes);
            com.fasterxml.jackson.databind.JsonNode accepted = worker.mapper.readTree(server.findAll(writes).getFirst().getBody());
            assertEquals(i == 1 ? "APPROVE" : "COMMENT", accepted.path("event").asText());
            assertEquals(1, accepted.path("comments").size());
            assertEquals(i, accepted.path("comments").get(0).path("line").asInt());
            assertTrue(accepted.path("comments").get(0).path("body").asText().contains("msg " + i));
            assertFalse(accepted.path("body").asText().contains("msg "));
        }
        assertEquals(3, lastCommentsPosted().inline().size());
        assertEquals("101", lastCommentsPosted().reviewRef());
    }
}
