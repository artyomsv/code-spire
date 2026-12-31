package dev.codespire.scm.bitbucket;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.port.PullRequestSink;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;

abstract class BitbucketCloudPullRequestFixture {
    static final RepoRef REPO = new RepoRef("acme", "app");
    static final String PRS = "/repositories/acme/app/pullrequests";

    WireMockServer wireMock;
    BitbucketCloudPullRequestSink sink;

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

    static PullRequestSink.NewPullRequest request() {
        return new PullRequestSink.NewPullRequest("spire/run_1", "main", "[factory] fix it", "body");
    }

    static com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder json(String body) {
        return aResponse().withHeader("Content-Type", "application/json").withBody(body);
    }

    void noExistingPullRequest() {
        wireMock.stubFor(get(urlPathEqualTo(PRS)).willReturn(json("{\"values\": []}")));
    }

    static String opened(long id) {
        return "{\"id\": " + id + ", \"links\": {\"html\": {\"href\": "
                + "\"https://bitbucket.org/acme/app/pull-requests/" + id + "\"}}}";
    }
}
