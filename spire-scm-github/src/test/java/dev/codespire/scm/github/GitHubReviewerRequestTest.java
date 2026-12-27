package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.port.PullRequestSink;
import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.UncheckedIOException;
import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Asking GitHub for a reviewer: what it answered, and not only its status, decides whether it did. */
class GitHubReviewerRequestTest {

    private static final RepoRef REPO = new RepoRef("acme", "app");
    private static final String REQUESTED = "/repos/acme/app/pulls/7/requested_reviewers";
    private static final PullRequestRef PR_7 = new PullRequestRef(7, "https://forge.example.test/TEST-pull/7", false);

    private WireMockServer wireMock;
    private GitHubPullRequestSink sink;

    @BeforeEach
    void start() {
        wireMock = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        wireMock.start();
        sink = new GitHubPullRequestSink(new GitHubClient(
                new GitHubConfig(wireMock.baseUrl(), "TEST-token-do-not-print", "unused"), new ObjectMapper()));
    }

    @AfterEach
    void stop() {
        wireMock.stop();
    }

    private void answers(int status, String body) {
        wireMock.stubFor(post(urlEqualTo(REQUESTED)).willReturn(aResponse().withStatus(status).withBody(body)));
    }

    private void ask(String... logins) {
        sink.requestReviewers(REPO, PR_7, List.of(logins));
    }

    private String refusal(String... logins) {
        return assertThrows(PullRequestSink.DeliveryUnavailable.class, () -> ask(logins)).getMessage();
    }

    @Test
    void requestsAReviewer() {
        answers(201, "{\"number\":7,\"requested_reviewers\":[{\"login\":\"TEST-other\"},{\"login\":\"TEST-reviewer\"}]}");
        ask("TEST-reviewer");
        wireMock.verify(1, postRequestedFor(urlEqualTo(REQUESTED)).withRequestBody(equalToJson("{\"reviewers\":[\"TEST-reviewer\"]}")));
    }

    @Test
    void aLoginInAnotherCaseIsTheSameLogin() {
        answers(201, "{\"requested_reviewers\":[{\"login\":\"Test-Reviewer\"}]}");
        assertDoesNotThrow(() -> ask("TEST-reviewer"));
    }

    /** Seen on GitHub on 2026-12-27: a login that does not exist gets a 201 and an empty list. */
    @Test
    void aLoginThatIsNotListedWasRefused() {
        answers(201, "{\"number\":7,\"requested_reviewers\":[]}");
        assertEquals("reviewer_not_added", refusal("TEST-reviewer"));
    }

    @Test
    void oneMissingLoginOfSeveralIsARefusal() {
        answers(201, "{\"requested_reviewers\":[{\"login\":\"TEST-reviewer\"}]}");
        assertEquals("reviewer_not_added", refusal("TEST-reviewer", "TEST-unknown"));
    }

    /** It says nothing about the login, so the operator must not read that the login is wrong. */
    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"requested_reviewers\":null}", "[]", ""})
    void anAnswerWithoutAListIsAFaultAndNoRefusal(String body) {
        answers(201, body);
        assertEquals(201, assertThrows(GitHubApiException.class, () -> ask("TEST-reviewer")).status());
    }

    @Test
    void anAnswerThatIsNoJsonIsAFaultAndNoRefusal() {
        answers(201, "<html>TEST-page</html>");
        assertThrows(UncheckedIOException.class, () -> ask("TEST-reviewer"));
    }

    @Test
    void aNonCollaboratorRequestIsDeliveryUnavailable() {
        answers(422, "{\"message\":\"Reviews may only be requested from collaborators.\"}");
        assertEquals("reviewer_not_collaborator", refusal("TEST-reviewer"));
    }

    /** Review of PR #196 (M-6): only the collaborator refusal is named so; another 422 keeps a name of its own. */
    @Test
    void anotherUnprocessableRefusalIsNotCalledNotACollaborator() {
        answers(422, "{\"message\":\"Review cannot be requested from pull request author.\"}");
        assertEquals("reviewer_request_unprocessable", refusal("TEST-reviewer"));
    }

    @Test
    void aServerFaultRequestingAReviewerPropagates() {
        answers(503, "");
        assertThrows(GitHubApiException.class, () -> ask("TEST-reviewer"));
    }
}
