package dev.codespire.scm.gitlab;

import dev.codespire.contract.port.PullRequestSink;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GitLabProposalReadTest extends GitLabPullRequestFixture {
    static final String ANSWER = """
            [{"iid":8,"id":7,"web_url":"https://test/8","state":"merged"},
             {"iid":7,"id":8,"web_url":"https://test/7","state":"closed"}]
            """;

    @Test
    void batchRequiresExactlyTheRequestedEndedProposals() {
        var url = urlEqualTo(MRS + "?scope=all&state=all&per_page=50&iids%5B%5D=7&iids%5B%5D=8");
        var numbers = List.of(7L, 8L);
        wireMock.stubFor(get(url).willReturn(json(ANSWER)));
        var results = sink.readEndedProposals(REPO, numbers);
        wireMock.verify(1, getRequestedFor(url));
        assertEquals(PullRequestSink.ProposalState.CLOSED, results.get(7L).state());
        assertEquals("https://test/7", results.get(7L).ref().url());
        assertEquals(PullRequestSink.ProposalState.MERGED, results.get(8L).state());
        assertEquals("https://test/8", results.get(8L).ref().url());
    }

    @Test
    void oneMalformedOrUnconfirmedRowInvalidatesTheBatch() {
        var url = urlEqualTo(MRS + "?scope=all&state=all&per_page=50&iids%5B%5D=7&iids%5B%5D=8");
        var numbers = List.of(7L, 8L);
        for (String invalid : List.of(
                ANSWER.replace("https://test/8", "invalid link"),
                ANSWER.replace("https://test/8", "ftp://test/8"),
                ANSWER.replace("https://test/8", ""),
                "[]",
                ANSWER.replace("closed", "opened"),
                ANSWER.replace("merged", "unknown"),
                ANSWER.replace("iid\":8", "iid\":7"),
                ANSWER.replace("iid\":8", "iid\":9"),
                ANSWER.replace("iid\":8", "iid\":8.5"),
                ANSWER.replace("closed\"", "closed\",\"merge_commit_sha\":\"abc\""))) {
            wireMock.stubFor(get(url).willReturn(json(invalid)));
            assertTrue(sink.readEndedProposals(REPO, numbers).isEmpty(), invalid);
        }
    }

    @Test
    void recoveryFindsOnlyTheClaimedProposalAfterClose() {
        wireMock.stubFor(get(urlPathEqualTo(MRS)).willReturn(json("""
                [{"iid":40,"web_url":"https://example.test/40","description":"body","state":"closed"},
                {"source_project_id":8,"target_project_id":7,"iid":41,"web_url":"https://example.test/41","description":"body","state":"closed"},
                {"source_project_id":7,"target_project_id":7,"iid":42,"web_url":"https://example.test/42","description":"body","state":"closed"}]
                """)));
        var observed = sink.recoverProposal(REPO, request()).orElseThrow();
        assertEquals(PullRequestSink.ProposalState.CLOSED, observed.state());
        assertEquals(42L, observed.ref().number());
        var another = new PullRequestSink.NewPullRequest("spire/run_1", "main", "[factory] fix it", "another");
        assertTrue(sink.recoverProposal(REPO, another).isEmpty());
    }

    @Test
    void readsTheReturnedNumberAfterTheProposalClosed() {
        wireMock.stubFor(get(urlEqualTo(MRS + "/42")).willReturn(json("""
                {"iid":42,"web_url":"https://example.test/42","state":"closed"}
                """)));
        assertEquals(PullRequestSink.ProposalState.CLOSED, sink.readProposal(REPO, 42).orElseThrow().state());
        wireMock.stubFor(get(urlEqualTo(MRS + "/43")).willReturn(json("""
                {"iid":42,"web_url":"https://example.test/42","state":"closed"}
                """)));
        assertTrue(sink.readProposal(REPO, 43).isEmpty());
    }

    @Test
    void contradictoryMergeEvidenceCannotConfirmAnIndividualRead() {
        for (String field : List.of("merge_commit_sha", "merged_at")) {
            String row = """
                    {"iid":42,"web_url":"https://test/42","state":"closed","%s":"unexpected"}
                    """.formatted(field);
            wireMock.stubFor(get(urlEqualTo(MRS + "/42")).willReturn(json(row)));
            assertTrue(sink.readProposal(REPO, 42).isEmpty());
        }
    }
}
