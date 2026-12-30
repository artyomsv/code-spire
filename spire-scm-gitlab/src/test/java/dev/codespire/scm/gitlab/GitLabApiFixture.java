package dev.codespire.scm.gitlab;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;

abstract class GitLabApiFixture {
    static WireMockServer server;
    static GitLabDiffSource diffSource;
    static GitLabClient client;
    GitLabCommentSink commentSink;
    static final RepoRef REPO = new RepoRef("sandbox", "demo-repo");
    // GitLab addresses the project by URL-encoded full path.
    static final String MR = "/projects/sandbox%2Fdemo-repo/merge_requests/42";

    @BeforeAll
    static void start() {
        server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        server.start();
        client = new GitLabClient(
                new GitLabConfig("http://localhost:" + server.port(), "test-token"),
                new ObjectMapper());
        diffSource = new GitLabDiffSource(client);
    }

    @AfterAll
    static void stop() {
        server.stop();
    }

    @BeforeEach
    void reset() {
        server.resetAll();
        // A fresh sink per test: it caches the MR's diff_refs for the life of a review, so a shared
        // instance would carry one test's SHAs into the next.
        commentSink = new GitLabCommentSink(client);
    }

}
