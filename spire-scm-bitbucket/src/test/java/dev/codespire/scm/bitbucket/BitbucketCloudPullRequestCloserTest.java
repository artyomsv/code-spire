package dev.codespire.scm.bitbucket;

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

class BitbucketCloudPullRequestCloserTest {

    private static final RepoRef REPO = new RepoRef("acme", "app");
    private static final String PRS = "/repositories/acme/app/pullrequests";

    private WireMockServer wireMock;
    private BitbucketCloudPullRequestSink sink;

    @BeforeEach
    void start() {
        wireMock = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        wireMock.start();
        sink = new BitbucketCloudPullRequestSink(new BitbucketCloudClient(
                new BitbucketCloudConfig(wireMock.baseUrl(), "TEST-bot",
                        "TEST-app-password-do-not-print", "TEST-secret"),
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
                {"id":7,"links":{"html":{"href":"https://forge.example.test/7"}},"state":"OPEN","merge_commit":null,
                 "author":{"account_id":"23"},"source":{"branch":{"name":"work"},"commit":{"hash":"%s"},
                 "repository":{"full_name":"acme/app"}},"destination":{"branch":{"name":"main"},"repository":{"full_name":"acme/app"}}}
                """.formatted(head);
        String path = PRS + "/7";
        wireMock.stubFor(get(urlEqualTo(path)).willReturn(json(pull)));
        wireMock.stubFor(post(urlEqualTo(path + "/decline")).willReturn(json("{}")));
        sink.close(target);
        for (String changed : new String[]{pull.replace("acme/app", "other/app"),
                pull.replace("work", "other"), pull.replace("23", "45"),
                pull.replace(head, "b".repeat(40)), pull.replace("main", "other"), pull.replace("null", "true")}) {
            wireMock.stubFor(get(urlEqualTo(path)).willReturn(json(changed)));
            assertThrows(IllegalStateException.class, () -> sink.close(target));
        }
        wireMock.stubFor(get(urlEqualTo(path)).willReturn(json(pull.replace("OPEN", "DECLINED"))));
        assertEquals(State.CLOSED, sink.inspect(target));
        assertThrows(IllegalStateException.class, () -> sink.close(target));
        wireMock.stubFor(get(urlEqualTo(path)).willReturn(json(pull.replace("OPEN", "MERGED"))));
        assertEquals(State.MERGED, sink.inspect(target));
        assertThrows(IllegalStateException.class, () -> sink.close(target));
        wireMock.verify(1, postRequestedFor(urlEqualTo(path + "/decline"))
                .withRequestBody(equalToJson("{}")));
        wireMock.verify(0, deleteRequestedFor(anyUrl()));
    }
}
