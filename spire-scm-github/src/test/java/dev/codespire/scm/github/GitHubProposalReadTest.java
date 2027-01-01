package dev.codespire.scm.github;

import dev.codespire.contract.port.PullRequestSink;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GitHubProposalReadTest extends GitHubPullRequestFixture {
    static final String ANSWER = """
            {"data":{"repository":{
              "p7":{"number":7,"url":"https://test/7","state":"CLOSED","merged":false},
              "p8":{"number":8,"url":"https://test/8","state":"MERGED","merged":true}}}}
            """;

    @Test
    void batchRequiresExactlyTheRequestedEndedProposals() {
        var url = urlEqualTo("/graphql");
        var numbers = List.of(7L, 8L);
        wireMock.stubFor(post(url).willReturn(json(ANSWER)));
        var results = sink.readEndedProposals(REPO, numbers);
        wireMock.verify(1, postRequestedFor(url));
        assertEquals(PullRequestSink.ProposalState.CLOSED, results.get(7L).state());
        assertEquals("https://test/7", results.get(7L).ref().url());
        assertEquals(PullRequestSink.ProposalState.MERGED, results.get(8L).state());
        assertEquals("https://test/8", results.get(8L).ref().url());
    }

    @Test
    void oneMalformedOrUnconfirmedRowInvalidatesTheBatch() {
        var url = urlEqualTo("/graphql");
        var numbers = List.of(7L, 8L);
        for (String invalid : List.of(
                ANSWER.replace("https://test/8", "invalid link"),
                ANSWER.replace("https://test/8", "ftp://test/8"),
                ANSWER.replace("https://test/8", ""),
                "{\"data\":{\"repository\":{}}}",
                ANSWER.replace("CLOSED", "OPEN"),
                ANSWER.replace("true", "false"),
                ANSWER.replace("false", "true"),
                ANSWER.replace("true", "null"),
                ANSWER.replace("number\":8", "number\":7"),
                ANSWER.replace("p7", "p9"),
                ANSWER.replace("url", "missing"))) {
            wireMock.stubFor(post(url).willReturn(json(invalid)));
            assertTrue(sink.readEndedProposals(REPO, numbers).isEmpty(), invalid);
        }
    }

    @Test
    void recoveryFindsOnlyTheClaimedProposalAfterClose() {
        wireMock.stubFor(get(urlPathEqualTo(PULLS)).willReturn(json("""
                [{"number":42,"html_url":"https://example.test/42","body":"body","state":"closed","merged_at":null}]
                """)));
        var observed = sink.recoverProposal(REPO, request()).orElseThrow();
        assertEquals(PullRequestSink.ProposalState.CLOSED, observed.state());
        assertEquals(42L, observed.ref().number());
        var another = new PullRequestSink.NewPullRequest("spire/run_1", "main", "[factory] fix it", "another");
        assertTrue(sink.recoverProposal(REPO, another).isEmpty());
    }

    @Test
    void readsTheReturnedNumberAfterTheProposalClosed() {
        wireMock.stubFor(get(urlEqualTo(PULLS + "/42")).willReturn(json("""
                {"number":42,"html_url":"https://example.test/42","state":"closed","merged":false}
                """)));
        assertEquals(PullRequestSink.ProposalState.CLOSED, sink.readProposal(REPO, 42).orElseThrow().state());
        wireMock.stubFor(get(urlEqualTo(PULLS + "/43")).willReturn(json("""
                {"number":42,"html_url":"https://example.test/42","state":"closed","merged":false}
                """)));
        assertTrue(sink.readProposal(REPO, 43).isEmpty());
    }

    @Test
    void aMergeTimestampContradictsAnUnmergedFlag() {
        wireMock.stubFor(get(urlEqualTo(PULLS + "/42")).willReturn(json("""
                {"number":42,"html_url":"https://example.test/42","state":"closed",
                 "merged":false,"merged_at":"2026-12-21T12:00:00Z"}
                """)));
        assertTrue(sink.readProposal(REPO, 42).isEmpty());
    }

    @Test
    void contradictoryMergeEvidenceCannotConfirmAnIndividualRead() {
        String merged = """
                {"number":42,"html_url":"https://test/42","state":"closed","merged":true}
                """;
        var url = urlEqualTo(PULLS + "/42");
        wireMock.stubFor(get(url).willReturn(json(merged)));
        assertEquals(PullRequestSink.ProposalState.MERGED, sink.readProposal(REPO, 42).orElseThrow().state());
        for (String state : List.of("open", "unknown", "")) {
            wireMock.stubFor(get(url).willReturn(json(merged.replace("closed", state))));
            assertTrue(sink.readProposal(REPO, 42).isEmpty());
        }
    }
}
