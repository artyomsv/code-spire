package dev.codespire.scm.gitlab;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.port.PullRequestSink;
import dev.codespire.contract.port.ScmType;
import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Opening a merge request on GitLab (SCM-MAPPING.md §8).
 *
 * <p>Two of §8's divergences are tested here rather than described, because both are silent when
 * wrong: the {@code iid}/{@code id} pair, and the fact that this forge does NOT refuse a duplicate.
 */
class GitLabPullRequestSinkTest {

    private static final RepoRef REPO = new RepoRef("acme", "app");
    /** GitLab addresses a project by URL-encoded {@code namespace/path}. */
    private static final String MRS = "/projects/acme%2Fapp/merge_requests";

    private WireMockServer wireMock;
    private GitLabPullRequestSink sink;

    @Test
    void batchRequiresExactlyTheRequestedEndedProposals() {
        String answer = """
                [{"iid":8,"id":7,"web_url":"https://test/8","state":"merged"},
                 {"iid":7,"id":8,"web_url":"https://test/7","state":"closed"}]
                """;
        var url = urlEqualTo(MRS + "?scope=all&state=all&per_page=50&iids%5B%5D=7&iids%5B%5D=8");
        var numbers = List.of(7L, 8L);
        wireMock.stubFor(get(url).willReturn(json(answer)));
        var results = sink.readEndedProposals(REPO, numbers);
        wireMock.verify(1, getRequestedFor(url));
        assertEquals(PullRequestSink.ProposalState.CLOSED, results.get(7L).state());
        assertEquals("https://test/7", results.get(7L).ref().url());
        assertEquals(PullRequestSink.ProposalState.MERGED, results.get(8L).state());
        assertEquals("https://test/8", results.get(8L).ref().url());

        for (String invalid : List.of(
                "[]",
                answer.replace("closed", "opened"),
                answer.replace("merged", "unknown"),
                answer.replace("iid\":8", "iid\":7"),
                answer.replace("iid\":8", "iid\":9"),
                answer.replace("iid\":8", "iid\":8.5"),
                answer.replace("closed\"", "closed\",\"merge_commit_sha\":\"abc\""))) {
            wireMock.stubFor(get(url).willReturn(json(invalid)));
            assertTrue(sink.readEndedProposals(REPO, numbers).isEmpty(), invalid);
        }
    }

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

    private static PullRequestSink.NewPullRequest request() {
        return new PullRequestSink.NewPullRequest("spire/run_1", "main", "[factory] fix it", "body");
    }

    private static com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder json(String body) {
        return aResponse().withHeader("Content-Type", "application/json").withBody(body);
    }

    private void noExistingMergeRequest() {
        wireMock.stubFor(get(urlPathEqualTo(MRS)).willReturn(json("[]")));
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
    void namesItsScm() {
        assertEquals(ScmType.GITLAB, sink.type());
    }

    /** The nested-free body GitLab takes, asserted whole — its field names match no other forge. */
    @Test
    void opensAMergeRequestWithGitLabsOwnFieldNames() {
        noExistingMergeRequest();
        wireMock.stubFor(post(urlEqualTo(MRS)).willReturn(json(
                "{\"id\": 90210, \"iid\": 42, \"web_url\": \"https://gitlab.com/acme/app/-/merge_requests/42\"}")));

        PullRequestRef opened = sink.open(REPO, request());

        assertEquals(42L, opened.number());
        wireMock.verify(postRequestedFor(urlEqualTo(MRS)).withRequestBody(equalToJson("""
                {"source_branch": "spire/run_1", "target_branch": "main",
                 "title": "[factory] fix it", "description": "body"}
                """)));
    }

    /**
     * <b>{@code iid}, never {@code id} — and the stub carries both so the wrong one is reachable.</b>
     *
     * <p>{@code id} is a GitLab-global identifier; {@code iid} is the number in the URL and in every
     * API path. Reading {@code id} produces a number that looks entirely valid, stores cleanly in
     * {@code factory_run.pr_id}, and addresses another project's merge request. Nothing fails.
     *
     * <p>A stub carrying only {@code iid} would let the mutation pass by returning zero, which the
     * ref refuses for an unrelated reason — so the two values must both be present AND differ.
     */
    @Test
    void theNumberIsTheProjectScopedIidAndNotTheGlobalId() {
        wireMock.stubFor(get(urlPathEqualTo(MRS)).willReturn(json(
                "[{\"id\": 90210, \"iid\": 42, \"web_url\": \"https://gitlab.com/acme/app/-/merge_requests/42\"}]")));

        assertEquals(42L, sink.findByHead(REPO, "spire/run_1", "main").orElseThrow().number());
    }

    /**
     * The lookup asks for {@code opened}, which is GitLab's spelling and nobody else's.
     *
     * <p>A wrong value is not an error on this API — an unrecognised state filter is ignored and
     * everything comes back, so a merged merge request would suppress a new one and nothing would
     * say why. That is the failure this assertion exists for, and it is invisible without it.
     */
    @Test
    void theLookupUsesGitLabsOwnSpellingOfTheOpenState() {
        noExistingMergeRequest();
        wireMock.stubFor(post(urlEqualTo(MRS)).willReturn(json(
                "{\"iid\": 1, \"web_url\": \"https://gitlab.com/acme/app/-/merge_requests/1\"}")));

        sink.open(REPO, request());

        wireMock.verify(getRequestedFor(urlPathEqualTo(MRS))
                .withQueryParam("state", equalTo("opened"))
                .withQueryParam("source_branch", equalTo("spire/run_1")));
    }

    /**
     * <b>GitLab does NOT refuse a duplicate, so the find-first call is the only guard.</b>
     *
     * <p>Unlike GitHub, a second create from the same source branch succeeds and opens a second merge
     * request. The stub therefore answers 201 to a POST — if the lookup did not stop it, this test
     * would see two merge requests and the caller would too.
     */
    @Test
    void aSecondCallOpensNothingBecauseThisForgeWouldHappilyOpenASecond() {
        wireMock.stubFor(get(urlPathEqualTo(MRS)).willReturn(json(
                "[{\"iid\": 7, \"web_url\": \"https://gitlab.com/acme/app/-/merge_requests/7\"}]")));
        wireMock.stubFor(post(urlEqualTo(MRS)).willReturn(json(
                "{\"iid\": 8, \"web_url\": \"https://gitlab.com/acme/app/-/merge_requests/8\"}")));

        assertEquals(7L, sink.open(REPO, request()).number());
        wireMock.verify(0, postRequestedFor(urlEqualTo(MRS)));
    }

    @Test
    void aBranchWithNoOpenMergeRequestAnswersEmpty() {
        noExistingMergeRequest();

        assertEquals(Optional.empty(), sink.findByHead(REPO, "spire/never-opened", "main"));
    }

    /** Empty is the answer that authorises opening one, so an unreachable forge must not give it. */
    @Test
    void aLookupThatCannotReachTheForgeThrowsRatherThanReportingNone() {
        wireMock.stubFor(get(urlPathEqualTo(MRS)).willReturn(aResponse().withStatus(503)));

        assertThrows(GitLabApiException.class, () -> sink.findByHead(REPO, "spire/run_1", "main"));
        assertThrows(GitLabApiException.class, () -> sink.open(REPO, request()));
        wireMock.verify(0, postRequestedFor(urlEqualTo(MRS)));
    }

    /** A run whose agent changed nothing is an outcome, not a permission fault. */
    @Test
    void aBranchWithNothingNewIsReportedAsNothingToPropose() {
        noExistingMergeRequest();
        wireMock.stubFor(post(urlEqualTo(MRS)).willReturn(aResponse().withStatus(409)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"message\": [\"No changes between spire/run_1 and main\"]}")));

        assertThrows(PullRequestSink.NothingToPropose.class, () -> sink.open(REPO, request()));
    }

    /** A racing second delivery answers the winner's merge request rather than failing. */
    @Test
    void aRacingSecondDeliveryAnswersTheMergeRequestTheFirstOpened() {
        wireMock.stubFor(get(urlPathEqualTo(MRS)).inScenario("race").whenScenarioStateIs("Started")
                .willReturn(json("[]")).willSetStateTo("opened"));
        wireMock.stubFor(get(urlPathEqualTo(MRS)).inScenario("race").whenScenarioStateIs("opened")
                .willReturn(json("[{\"iid\": 9, \"web_url\": \"https://gitlab.com/acme/app/-/merge_requests/9\"}]")));
        wireMock.stubFor(post(urlEqualTo(MRS)).willReturn(aResponse().withStatus(409)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"message\": [\"Another open merge request already exists for this source branch\"]}")));

        assertEquals(9L, sink.open(REPO, request()).number());
    }

    /** Any other failure stays what the forge said — the cause is what an operator must read. */
    @Test
    void aPermissionFailureIsReportedAsItself() {
        noExistingMergeRequest();
        wireMock.stubFor(post(urlEqualTo(MRS)).willReturn(aResponse().withStatus(403)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"message\": \"403 Forbidden\"}")));

        assertThrows(GitLabApiException.class, () -> sink.open(REPO, request()));
    }

    /** A 2xx carrying no iid is a failure, not a merge request numbered zero. */
    @Test
    void aSuccessResponseWithNoIidIsRefused() {
        noExistingMergeRequest();
        wireMock.stubFor(post(urlEqualTo(MRS)).willReturn(json(
                "{\"id\": 90210, \"web_url\": \"https://gitlab.com/x/-/merge_requests/1\"}")));

        assertThrows(GitLabApiException.class, () -> sink.open(REPO, request()));
    }

    /**
     * <b>A merge request from this source onto a DIFFERENT target is not this run's delivery.</b>
     *
     * <p>A merge request is unique per (source, target) pair, and GitLab will hold
     * {@code spire/x → main} and {@code spire/x → develop} open at once. A lookup keyed on the
     * source alone answers whichever came first, and the caller records it as this run's output
     * while the merge request that should exist never opens.
     */
    @Test
    void aMergeRequestOntoAnotherTargetIsNotThisRunsDelivery() {
        wireMock.stubFor(get(urlPathEqualTo(MRS)).withQueryParam("target_branch", equalTo("develop"))
                .willReturn(json("[{\"iid\": 99, \"web_url\": \"https://gitlab.com/acme/app/-/merge_requests/99\"}]")));
        wireMock.stubFor(get(urlPathEqualTo(MRS)).withQueryParam("target_branch", equalTo("main"))
                .willReturn(json("[]")));
        wireMock.stubFor(post(urlEqualTo(MRS)).willReturn(json(
                "{\"iid\": 100, \"web_url\": \"https://gitlab.com/acme/app/-/merge_requests/100\"}")));

        assertEquals(99L, sink.findByHead(REPO, "spire/run_1", "develop").orElseThrow().number());
        assertEquals(100L, sink.open(REPO, request()).number());
    }

    /**
     * A 2xx carrying no web_url is refused — the half of {@code read} GitLab was not exercising.
     *
     * <p>The GitHub and Bitbucket suites both had this and GitLab did not, so deleting
     * {@code url.isBlank()} from this adapter alone left it green. That is the two-scrubbers trap
     * arriving in the tests instead of the production code.
     */
    @Test
    void aSuccessResponseWithNoWebUrlIsRefused() {
        noExistingMergeRequest();
        wireMock.stubFor(post(urlEqualTo(MRS)).willReturn(json("{\"iid\": 42}")));

        assertThrows(GitLabApiException.class, () -> sink.open(REPO, request()));
    }

    /** The nothing-to-propose message names the branch, so an operator reads which one. */
    @Test
    void theNothingToProposeMessageNamesTheBranch() {
        noExistingMergeRequest();
        wireMock.stubFor(post(urlEqualTo(MRS)).willReturn(aResponse().withStatus(409)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"message\": [\"No changes between spire/run_1 and main\"]}")));

        PullRequestSink.NothingToPropose nothing = assertThrows(
                PullRequestSink.NothingToPropose.class, () -> sink.open(REPO, request()));
        assertTrue(nothing.getMessage().contains("spire/run_1"), nothing.getMessage());
    }

    /** That wording on another status is still a fault — see the GitHub suite for the argument. */
    @Test
    void thatWordingOnADifferentStatusIsStillAFault() {
        noExistingMergeRequest();
        wireMock.stubFor(post(urlEqualTo(MRS)).willReturn(aResponse().withStatus(502)
                .withHeader("Content-Type", "text/html")
                .withBody("<html><body>Bad gateway: no changes here</body></html>")));

        assertThrows(GitLabApiException.class, () -> sink.open(REPO, request()));
    }

    /** And a refusal the re-read cannot confirm stays a failure rather than inventing a success. */
    @Test
    void aRefusalTheReReadCannotConfirmStaysAFailure() {
        noExistingMergeRequest();
        wireMock.stubFor(post(urlEqualTo(MRS)).willReturn(aResponse().withStatus(409)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"message\": [\"Something else entirely\"]}")));

        assertThrows(GitLabApiException.class, () -> sink.open(REPO, request()));
    }

    @Test
    void aLookupWithNoBranchIsRefused() {
        for (String nothing : new String[] {null, "", "   "}) {
            assertThrows(IllegalArgumentException.class, () -> sink.findByHead(REPO, nothing, "main"),
                    "head=" + nothing);
        }
    }

    /** A nested namespace is encoded whole — GitLab projects legitimately nest several deep. */
    @Test
    void aNestedProjectNamespaceIsAddressedCorrectly() {
        RepoRef nested = new RepoRef("acme/platform/team", "app");
        String path = "/projects/acme%2Fplatform%2Fteam%2Fapp/merge_requests";
        wireMock.stubFor(get(urlPathEqualTo(path)).willReturn(json("[]")));

        assertTrue(sink.findByHead(nested, "spire/run_1", "main").isEmpty());
        wireMock.verify(getRequestedFor(urlPathEqualTo(path)));
    }

    private String draftResponse(Object state) {
        var json=new ObjectMapper();var node=json.createObjectNode();node.put("iid",901).put("web_url","https://forge.example.test/TEST-merge/901");
        if(state!=null)node.set("draft",json.valueToTree(state));return node.toString();
    }
    private String draftList(Object state) { return "["+draftResponse(state)+"]"; }
    private PullRequestSink.NewPullRequest draftRequest() {
        return new PullRequestSink.NewPullRequest("spire/TEST-prepared","main","TEST prepared work","TEST tracker references",true);
    }
    @Test void requestsTheNativeDraftState() throws Exception {
        assertTrue(sink.supportsDrafts());noExistingMergeRequest();
        wireMock.stubFor(post(urlEqualTo(MRS)).willReturn(json(draftResponse(true))));
        assertEquals(Boolean.TRUE,sink.open(REPO,draftRequest()).draft());
        var sent=new ObjectMapper().readTree(wireMock.findAll(postRequestedFor(urlEqualTo(MRS))).getFirst().getBodyAsString());
        assertEquals("Draft: TEST prepared work",sent.path("title").asText());
    }
    @Test void regularDeliveryDoesNotAcquireDraftSemantics() throws Exception {
        noExistingMergeRequest();wireMock.stubFor(post(urlEqualTo(MRS)).willReturn(json(draftResponse(false))));
        assertEquals(Boolean.FALSE,sink.open(REPO,draftRequest().withDraft(false)).draft());
        var sent=new ObjectMapper().readTree(wireMock.findAll(postRequestedFor(urlEqualTo(MRS))).getFirst().getBodyAsString());
        assertEquals("TEST prepared work",sent.path("title").asText());
    }
    @Test void anExistingDraftIsReusedWithoutAnotherPost() {
        wireMock.stubFor(get(urlPathEqualTo(MRS)).willReturn(json(draftList(true))));
        assertEquals(Boolean.TRUE,sink.open(REPO,draftRequest()).draft());wireMock.verify(0,postRequestedFor(urlEqualTo(MRS)));
    }
    @Test void anExistingRegularRequestCannotSatisfyDraftDelivery() {
        wireMock.stubFor(get(urlPathEqualTo(MRS)).willReturn(json(draftList(false))));
        assertEquals("draft_pr_not_observed",assertThrows(PullRequestSink.DeliveryUnavailable.class,()->sink.open(REPO,draftRequest())).getMessage());
        wireMock.verify(0,postRequestedFor(urlEqualTo(MRS)));
    }
    @Test void unknownExistingDraftStateCannotAuthorizeDelivery() {
        wireMock.stubFor(get(urlPathEqualTo(MRS)).willReturn(json(draftList(null))));
        assertThrows(PullRequestSink.DeliveryUnavailable.class,()->sink.open(REPO,draftRequest()));wireMock.verify(0,postRequestedFor(urlEqualTo(MRS)));
    }
    @Test void aRegularCreateResponseCannotBeReportedAsDraft() {
        noExistingMergeRequest();wireMock.stubFor(post(urlEqualTo(MRS)).willReturn(json(draftResponse(false))));
        assertThrows(PullRequestSink.DeliveryUnavailable.class,()->sink.open(REPO,draftRequest()));wireMock.verify(1,postRequestedFor(urlEqualTo(MRS)));
    }
    @Test void malformedDraftStateStaysUnknown() {
        wireMock.stubFor(get(urlPathEqualTo(MRS)).willReturn(json(draftList("true"))));
        org.junit.jupiter.api.Assertions.assertNull(sink.findByHead(REPO,"spire/TEST-prepared","main").orElseThrow().draft());
    }
    @Test void duplicateRecoveryCannotClaimARegularRequestAsDraft() {
        wireMock.stubFor(get(urlPathEqualTo(MRS)).inScenario("TEST-draft-race").whenScenarioStateIs("Started")
                .willSetStateTo("TEST-existing").willReturn(json("[]")));
        wireMock.stubFor(get(urlPathEqualTo(MRS)).inScenario("TEST-draft-race").whenScenarioStateIs("TEST-existing").willReturn(json(draftList(false))));
        wireMock.stubFor(post(urlEqualTo(MRS)).willReturn(aResponse().withStatus(409).withBody("TEST duplicate request")));
        assertThrows(PullRequestSink.DeliveryUnavailable.class,()->sink.open(REPO,draftRequest()));
        wireMock.verify(2,getRequestedFor(urlPathEqualTo(MRS)));wireMock.verify(1,postRequestedFor(urlEqualTo(MRS)));
    }
}
