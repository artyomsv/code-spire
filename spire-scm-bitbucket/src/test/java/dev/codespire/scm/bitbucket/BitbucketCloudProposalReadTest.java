package dev.codespire.scm.bitbucket;

import dev.codespire.contract.port.PullRequestSink;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BitbucketCloudProposalReadTest extends BitbucketCloudPullRequestFixture {
    static final String ANSWER = """
            {"values":[{"id":7,"links":{"html":{"href":"https://test/7"}},"state":"DECLINED"},
                       {"id":8,"links":{"html":{"href":"https://test/8"}},"state":"MERGED"}]}
            """;

    @Test
    void batchRequiresExactlyTheRequestedEndedProposals() {
        var url = urlEqualTo(PRS + "?state=DECLINED&state=SUPERSEDED&state=MERGED&pagelen=50&q=id%3D7+OR+id%3D8");
        var numbers = List.of(7L, 8L);
        wireMock.stubFor(get(url).willReturn(json(ANSWER)));
        var results = sink.readEndedProposals(REPO, numbers);
        wireMock.verify(1, getRequestedFor(url));
        assertEquals(PullRequestSink.ProposalState.CLOSED, results.get(7L).state());
        assertEquals("https://test/7", results.get(7L).ref().url());
        assertEquals(PullRequestSink.ProposalState.MERGED, results.get(8L).state());
        assertEquals("https://test/8", results.get(8L).ref().url());

        wireMock.stubFor(get(url).willReturn(json(ANSWER.replace("DECLINED", "SUPERSEDED"))));
        assertEquals(PullRequestSink.ProposalState.CLOSED, sink.readEndedProposals(REPO, numbers).get(7L).state());
    }

    @Test
    void oneMalformedOrUnconfirmedRowInvalidatesTheBatch() {
        var url = urlEqualTo(PRS + "?state=DECLINED&state=SUPERSEDED&state=MERGED&pagelen=50&q=id%3D7+OR+id%3D8");
        var numbers = List.of(7L, 8L);
        for (String invalid : List.of(
                ANSWER.replace("https://test/8", "invalid link"),
                ANSWER.replace("https://test/8", "ftp://test/8"),
                ANSWER.replace("https://test/8", ""),
                "{\"values\":[]}",
                ANSWER.replace("DECLINED", "OPEN"),
                ANSWER.replace("MERGED", "unknown"),
                ANSWER.replace("id\":8", "id\":7"),
                ANSWER.replace("id\":8", "id\":9"),
                ANSWER.replace("id\":8", "id\":null"),
                ANSWER.replace("DECLINED\"", "DECLINED\",\"merge_commit\":{\"hash\":\"abc\"}"))) {
            wireMock.stubFor(get(url).willReturn(json(invalid)));
            assertTrue(sink.readEndedProposals(REPO, numbers).isEmpty(), invalid);
        }
    }

    @Test
    void recoveryFindsOnlyTheClaimedProposalAfterClose() {
        wireMock.stubFor(get(urlPathEqualTo(PRS)).willReturn(json("""
                {"values":[{"id":40,"links":{"html":{"href":"https://example.test/40"}},"description":"body","state":"DECLINED"},
                {"source":{"repository":{"uuid":"{fork}"}},"destination":{"repository":{"uuid":"{repo}"}},"id":41,"links":{"html":{"href":"https://example.test/41"}},"description":"body","state":"DECLINED"},
                {"source":{"repository":{"uuid":"{repo}"}},"destination":{"repository":{"uuid":"{repo}"}},"id":42,"links":{"html":{"href":"https://example.test/42"}},"description":"body","state":"DECLINED"}]}
                """)));
        var observed = sink.recoverProposal(REPO, request()).orElseThrow();
        assertEquals(PullRequestSink.ProposalState.CLOSED, observed.state());
        assertEquals(42L, observed.ref().number());
        var another = new PullRequestSink.NewPullRequest("spire/run_1", "main", "[factory] fix it", "another");
        assertTrue(sink.recoverProposal(REPO, another).isEmpty());
    }

    @Test
    void readsTheReturnedNumberAfterTheProposalClosed() {
        wireMock.stubFor(get(urlEqualTo(PRS + "/42")).willReturn(json("""
                {"id":42,"links":{"html":{"href":"https://example.test/42"}},"state":"DECLINED"}
                """)));
        assertEquals(PullRequestSink.ProposalState.CLOSED, sink.readProposal(REPO, 42).orElseThrow().state());
        wireMock.stubFor(get(urlEqualTo(PRS + "/43")).willReturn(json("""
                {"id":42,"links":{"html":{"href":"https://example.test/42"}},"state":"DECLINED"}
                """)));
        assertTrue(sink.readProposal(REPO, 43).isEmpty());
    }

    @Test
    void contradictoryMergeEvidenceCannotConfirmAnIndividualRead() {
        for (String state : List.of("DECLINED", "SUPERSEDED")) {
            String row = """
                    {"id":42,"links":{"html":{"href":"https://test/42"}},"state":"%s","merge_commit":{"hash":"abc"}}
                    """.formatted(state);
            wireMock.stubFor(get(urlEqualTo(PRS + "/42")).willReturn(json(row)));
            assertTrue(sink.readProposal(REPO, 42).isEmpty());
        }
    }
}
