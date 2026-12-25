package dev.codespire.scm.gitlab;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.port.PullRequestCloser.State;
import dev.codespire.contract.port.PullRequestCloser.Target;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GitLabPullRequestCloserTest {

    private static final RepoRef REPO = new RepoRef("acme", "app");
    /** GitLab addresses a project by URL-encoded {@code namespace/path}. */
    private static final String MRS = "/projects/acme%2Fapp/merge_requests";

    private WireMockServer wireMock;
    private GitLabPullRequestSink sink;

    @BeforeEach
    void start() {
        wireMock = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        wireMock.start();
        sink = new GitLabPullRequestSink(new GitLabClient(
                new GitLabConfig(wireMock.baseUrl(), "TEST-token-do-not-print"),
                new ObjectMapper()));
    }

    @AfterEach
    void stop() {
        wireMock.stop();
    }

    private static com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder json(String body) {
        return aResponse().withHeader("Content-Type", "application/json").withBody(body);
    }

    @Test void closesOnlyTheExactUnmergedRequestAndLeavesTheBranch() {
        String head = "a".repeat(40);
        Target target = new Target(
                REPO, 7, "https://forge.example.test/7", "23", "work", "main", head);
        String pull = """
                {"iid":7,"web_url":"https://forge.example.test/7","state":"opened","merged_at":null,"author":{"id":23},
                 "project_id":9,"source_project_id":9,"target_project_id":9,
                 "source_branch":"work","target_branch":"main","sha":"%s"}
                """.formatted(head);
        String path = MRS + "/7";
        wireMock.stubFor(get(urlEqualTo(path)).willReturn(json(pull)));
        wireMock.stubFor(put(urlEqualTo(path)).willReturn(json("{}")));
        sink.close(target);
        for (String changed : new String[]{pull.replace("source_project_id\":9", "source_project_id\":8"),
                pull.replace("work", "other"), pull.replace("23", "45"),
                pull.replace(head, "b".repeat(40)), pull.replace("main", "other"), pull.replace("null", "true")}) {
            wireMock.stubFor(get(urlEqualTo(path)).willReturn(json(changed)));
            assertThrows(IllegalStateException.class, () -> sink.close(target));
        }
        wireMock.stubFor(get(urlEqualTo(path)).willReturn(json(pull.replace("opened", "closed"))));
        assertEquals(State.CLOSED, sink.inspect(target));
        assertThrows(IllegalStateException.class, () -> sink.close(target));
        wireMock.stubFor(get(urlEqualTo(path)).willReturn(json(pull.replace("opened", "merged"))));
        assertEquals(State.MERGED, sink.inspect(target));
        assertThrows(IllegalStateException.class, () -> sink.close(target));
        wireMock.verify(1, putRequestedFor(urlEqualTo(path))
                .withRequestBody(equalToJson("{\"state_event\":\"close\"}")));
        wireMock.verify(0, deleteRequestedFor(anyUrl()));
    }
}
