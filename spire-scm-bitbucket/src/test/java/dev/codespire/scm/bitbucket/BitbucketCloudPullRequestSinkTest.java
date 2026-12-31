package dev.codespire.scm.bitbucket;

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
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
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
 * Opening a pull request on Bitbucket Cloud (SCM-MAPPING.md §8).
 *
 * <p>Its request body NESTS where the other two are flat, and a wrong nesting does not fail: Jackson's
 * {@code path(...)} reads a missing node as an empty one, so the branch would simply be absent and the
 * forge would answer an error about something else. That is what most of these assert.
 */
class BitbucketCloudPullRequestSinkTest {

    private static final RepoRef REPO = new RepoRef("acme", "app");
    private static final String PRS = "/repositories/acme/app/pullrequests";

    private WireMockServer wireMock;
    private BitbucketCloudPullRequestSink sink;

    @Test
    void batchRequiresExactlyTheRequestedEndedProposals() {
        String answer = """
                {"values":[{"id":7,"links":{"html":{"href":"https://test/7"}},"state":"DECLINED"},
                           {"id":8,"links":{"html":{"href":"https://test/8"}},"state":"MERGED"}]}
                """;
        var url = urlEqualTo(PRS + "?state=DECLINED&state=SUPERSEDED&state=MERGED&pagelen=50&q=id%3D7+OR+id%3D8");
        var numbers = List.of(7L, 8L);
        wireMock.stubFor(get(url).willReturn(json(answer)));
        var results = sink.readEndedProposals(REPO, numbers);
        wireMock.verify(1, getRequestedFor(url));
        assertEquals(PullRequestSink.ProposalState.CLOSED, results.get(7L).state());
        assertEquals("https://test/7", results.get(7L).ref().url());
        assertEquals(PullRequestSink.ProposalState.MERGED, results.get(8L).state());
        assertEquals("https://test/8", results.get(8L).ref().url());

        wireMock.stubFor(get(url).willReturn(json(answer.replace("DECLINED", "SUPERSEDED"))));
        assertEquals(PullRequestSink.ProposalState.CLOSED, sink.readEndedProposals(REPO, numbers).get(7L).state());

        for (String invalid : List.of(
                "{\"values\":[]}",
                answer.replace("DECLINED", "OPEN"),
                answer.replace("MERGED", "unknown"),
                answer.replace("id\":8", "id\":7"),
                answer.replace("id\":8", "id\":9"),
                answer.replace("id\":8", "id\":null"),
                answer.replace("DECLINED\"", "DECLINED\",\"merge_commit\":{\"hash\":\"abc\"}"))) {
            wireMock.stubFor(get(url).willReturn(json(invalid)));
            assertTrue(sink.readEndedProposals(REPO, numbers).isEmpty(), invalid);
        }
    }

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

    private static PullRequestSink.NewPullRequest request() {
        return new PullRequestSink.NewPullRequest("spire/run_1", "main", "[factory] fix it", "body");
    }

    private static com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder json(String body) {
        return aResponse().withHeader("Content-Type", "application/json").withBody(body);
    }

    private void noExistingPullRequest() {
        wireMock.stubFor(get(urlPathEqualTo(PRS)).willReturn(json("{\"values\": []}")));
    }

    private static String opened(long id) {
        return "{\"id\": " + id + ", \"links\": {\"html\": {\"href\": "
                + "\"https://bitbucket.org/acme/app/pull-requests/" + id + "\"}}}";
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
    void namesItsScm() {
        assertEquals(ScmType.BITBUCKET_CLOUD, sink.type());
    }

    /**
     * <b>The nested body, asserted whole.</b>
     *
     * <p>A branch is {@code source.branch.name} here and {@code head} on GitHub and
     * {@code source_branch} on GitLab. Getting the nesting wrong sends a request with no branch in it
     * at all, and the forge answers about a missing field rather than about the one that is wrong.
     */
    @Test
    void opensAPullRequestWithBitbucketsNestedBranchFields() {
        noExistingPullRequest();
        wireMock.stubFor(post(urlEqualTo(PRS)).willReturn(json(opened(42))));

        PullRequestRef ref = sink.open(REPO, request());

        assertEquals(42L, ref.number());
        assertEquals("https://bitbucket.org/acme/app/pull-requests/42", ref.url());
        wireMock.verify(postRequestedFor(urlEqualTo(PRS)).withRequestBody(equalToJson("""
                {"draft": false, "title": "[factory] fix it", "description": "body",
                 "source": {"branch": {"name": "spire/run_1"}},
                 "destination": {"branch": {"name": "main"}}}
                """)));
    }

    /**
     * The URL is read from the nested link, which is the one value no caller can rebuild.
     *
     * <p>Asserted as an exact string rather than "not blank": a wrong path through the JSON yields an
     * empty node, and the ref's own guard would then refuse it for the right reason but the wrong
     * cause. This pins that the correct nesting was read.
     */
    @Test
    void theWebUrlIsReadFromTheNestedHtmlLink() {
        wireMock.stubFor(get(urlPathEqualTo(PRS)).willReturn(json("{\"values\": [" + opened(7) + "]}")));

        assertEquals("https://bitbucket.org/acme/app/pull-requests/7",
                sink.findByHead(REPO, "spire/run_1", "main").orElseThrow().url());
    }

    /**
     * The lookup filters through Bitbucket's own query language, on branch AND state.
     *
     * <p>Dropping the state clause would let a MERGED pull request suppress a new one; dropping the
     * branch clause would answer the newest pull request in the repository, which is worse — the
     * caller would record someone else's pull request as the run's output.
     */
    @Test
    void theLookupFiltersOnTheBranchAndOnTheOpenState() {
        noExistingPullRequest();
        wireMock.stubFor(post(urlEqualTo(PRS)).willReturn(json(opened(1))));

        sink.open(REPO, request());

        wireMock.verify(getRequestedFor(urlPathEqualTo(PRS))
                .withQueryParam("q", containing("source.branch.name=\"spire/run_1\""))
                .withQueryParam("q", containing("state=\"OPEN\"")));
    }

    /** Bitbucket does not refuse a duplicate either, so the lookup is the only guard here too. */
    @Test
    void aSecondCallOpensNothingBecauseThisForgeWouldHappilyOpenASecond() {
        wireMock.stubFor(get(urlPathEqualTo(PRS)).willReturn(json("{\"values\": [" + opened(7) + "]}")));
        wireMock.stubFor(post(urlEqualTo(PRS)).willReturn(json(opened(8))));

        assertEquals(7L, sink.open(REPO, request()).number());
        wireMock.verify(0, postRequestedFor(urlEqualTo(PRS)));
    }

    /** An empty page answers empty — and the envelope is {@code values}, not a bare array. */
    @Test
    void aBranchWithNoOpenPullRequestAnswersEmpty() {
        noExistingPullRequest();

        assertEquals(Optional.empty(), sink.findByHead(REPO, "spire/never-opened", "main"));
    }

    /** Empty is the answer that authorises opening one, so an unreachable forge must not give it. */
    @Test
    void aLookupThatCannotReachTheForgeThrowsRatherThanReportingNone() {
        wireMock.stubFor(get(urlPathEqualTo(PRS)).willReturn(aResponse().withStatus(503)));

        assertThrows(BitbucketApiException.class, () -> sink.findByHead(REPO, "spire/run_1", "main"));
        assertThrows(BitbucketApiException.class, () -> sink.open(REPO, request()));
        wireMock.verify(0, postRequestedFor(urlEqualTo(PRS)));
    }

    /** A run whose agent changed nothing is an outcome, not a permission fault. */
    @Test
    void aBranchWithNothingNewIsReportedAsNothingToPropose() {
        noExistingPullRequest();
        wireMock.stubFor(post(urlEqualTo(PRS)).willReturn(aResponse().withStatus(400)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"error\": {\"message\": \"There are no changes to be pulled\"}}")));

        assertThrows(PullRequestSink.NothingToPropose.class, () -> sink.open(REPO, request()));
    }

    /** A racing second delivery answers the winner's pull request rather than failing. */
    @Test
    void aRacingSecondDeliveryAnswersThePullRequestTheFirstOpened() {
        wireMock.stubFor(get(urlPathEqualTo(PRS)).inScenario("race").whenScenarioStateIs("Started")
                .willReturn(json("{\"values\": []}")).willSetStateTo("opened"));
        wireMock.stubFor(get(urlPathEqualTo(PRS)).inScenario("race").whenScenarioStateIs("opened")
                .willReturn(json("{\"values\": [" + opened(9) + "]}")));
        wireMock.stubFor(post(urlEqualTo(PRS)).willReturn(aResponse().withStatus(400)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"error\": {\"message\": \"A pull request already exists for this branch\"}}")));

        assertEquals(9L, sink.open(REPO, request()).number());
    }

    /** Any other failure stays what the forge said. */
    @Test
    void aPermissionFailureIsReportedAsItself() {
        noExistingPullRequest();
        wireMock.stubFor(post(urlEqualTo(PRS)).willReturn(aResponse().withStatus(403)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"error\": {\"message\": \"Forbidden\"}}")));

        assertThrows(BitbucketApiException.class, () -> sink.open(REPO, request()));
    }

    /** A 2xx carrying no id, or no link, is a failure rather than a pull request numbered zero. */
    @Test
    void aSuccessResponseMissingEitherHalfIsRefused() {
        noExistingPullRequest();
        wireMock.stubFor(post(urlEqualTo(PRS)).willReturn(json(
                "{\"links\": {\"html\": {\"href\": \"https://bitbucket.org/x/1\"}}}")));
        assertThrows(BitbucketApiException.class, () -> sink.open(REPO, request()));

        wireMock.stubFor(post(urlEqualTo(PRS)).willReturn(json("{\"id\": 42}")));
        assertThrows(BitbucketApiException.class, () -> sink.open(REPO, request()));
    }

    /**
     * <b>A pull request onto a DIFFERENT destination is not this run's delivery.</b>
     *
     * <p>Bitbucket will hold two open from one source onto different destinations, so a lookup
     * keyed on the source alone records the wrong one as this run's output.
     */
    @Test
    void aPullRequestOntoAnotherDestinationIsNotThisRunsDelivery() {
        wireMock.stubFor(get(urlPathEqualTo(PRS))
                .withQueryParam("q", containing("destination.branch.name=\"develop\""))
                .willReturn(json("{\"values\": [" + opened(99) + "]}")));
        wireMock.stubFor(get(urlPathEqualTo(PRS))
                .withQueryParam("q", containing("destination.branch.name=\"main\""))
                .willReturn(json("{\"values\": []}")));
        wireMock.stubFor(post(urlEqualTo(PRS)).willReturn(json(opened(100))));

        assertEquals(99L, sink.findByHead(REPO, "spire/run_1", "develop").orElseThrow().number());
        assertEquals(100L, sink.open(REPO, request()).number());
    }

    /**
     * <b>A branch name carrying a quote is REFUSED, not escaped.</b>
     *
     * <p>This is the one place in the three adapters where a value goes into a query LANGUAGE
     * rather than a parameter. {@code "} is legal in a git refname, and {@code URLEncoder} protects
     * the transport, not the parser — the quote arrives decoded and terminates the clause.
     * {@code x" OR state="OPEN} would widen it to the repository's first open pull request, which
     * the caller then records as this run's delivery. Reachable: {@code /fix} reads the source
     * branch from the webhook projection, and a pull-request author controls it.
     *
     * <p>Refused rather than escaped, because Bitbucket's escaping rule for this language is not
     * something this repository has verified and a wrong escape is indistinguishable from none.
     */
    @Test
    void aBranchNameThatWouldAlterTheQueryIsRefused() {
        for (String hostile : new String[] {"x\" OR state=\"OPEN", "x\\", "spire/a\"b"}) {
            assertThrows(IllegalArgumentException.class,
                    () -> sink.findByHead(REPO, hostile, "main"), "head=" + hostile);
            assertThrows(IllegalArgumentException.class,
                    () -> sink.findByHead(REPO, "spire/run_1", hostile), "base=" + hostile);
        }
        // And nothing reached the forge on any of them.
        wireMock.verify(0, getRequestedFor(urlPathEqualTo(PRS)));
    }

    /** The nothing-to-propose message names the branch, so an operator reads which one. */
    @Test
    void theNothingToProposeMessageNamesTheBranch() {
        noExistingPullRequest();
        wireMock.stubFor(post(urlEqualTo(PRS)).willReturn(aResponse().withStatus(400)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"error\": {\"message\": \"There are no changes to be pulled\"}}")));

        PullRequestSink.NothingToPropose nothing = assertThrows(
                PullRequestSink.NothingToPropose.class, () -> sink.open(REPO, request()));
        assertTrue(nothing.getMessage().contains("spire/run_1"), nothing.getMessage());
    }

    /**
     * The FULL phrase is what counts, not its most generic fragment.
     *
     * <p>This constant was {@code "no changes"} until a review pointed out that two generic words
     * matched against a 500-character body snippet will eventually match something else — and a
     * false match reports a real failure as "the agent changed nothing".
     */
    @Test
    void aDifferentMessageMentioningChangesIsStillAFault() {
        noExistingPullRequest();
        wireMock.stubFor(post(urlEqualTo(PRS)).willReturn(aResponse().withStatus(400)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"error\": {\"message\": \"You have no changes permission on this repo\"}}")));

        assertThrows(BitbucketApiException.class, () -> sink.open(REPO, request()));
    }

    @Test
    void aLookupWithNoBranchIsRefused() {
        for (String nothing : new String[] {null, "", "   "}) {
            assertThrows(IllegalArgumentException.class, () -> sink.findByHead(REPO, nothing, "main"),
                    "head=" + nothing);
        }
    }

    private String draftResponse(Object state) {
        var json=new ObjectMapper();var node=json.createObjectNode();node.put("id",901);node.putObject("links").putObject("html").put("href","https://forge.example.test/TEST-pull/901");
        if(state!=null)node.set("draft",json.valueToTree(state));return node.toString();
    }
    private String draftList(Object state) { return "{\"values\":["+draftResponse(state)+"]}"; }
    private PullRequestSink.NewPullRequest draftRequest() {
        return new PullRequestSink.NewPullRequest("spire/TEST-prepared","main","TEST prepared work","TEST tracker references",true);
    }
    @Test void requestsTheNativeDraftState() throws Exception {
        assertTrue(sink.supportsDrafts());noExistingPullRequest();
        wireMock.stubFor(post(urlEqualTo(PRS)).willReturn(json(draftResponse(true))));
        assertEquals(Boolean.TRUE,sink.open(REPO,draftRequest()).draft());
        var sent=new ObjectMapper().readTree(wireMock.findAll(postRequestedFor(urlEqualTo(PRS))).getFirst().getBodyAsString());
        assertTrue(sent.path("draft").isBoolean());assertTrue(sent.path("draft").booleanValue());
    }
    @Test void regularDeliveryDoesNotAcquireDraftSemantics() throws Exception {
        noExistingPullRequest();wireMock.stubFor(post(urlEqualTo(PRS)).willReturn(json(draftResponse(false))));
        assertEquals(Boolean.FALSE,sink.open(REPO,draftRequest().withDraft(false)).draft());
        var sent=new ObjectMapper().readTree(wireMock.findAll(postRequestedFor(urlEqualTo(PRS))).getFirst().getBodyAsString());
        assertTrue(sent.path("draft").isBoolean());org.junit.jupiter.api.Assertions.assertFalse(sent.path("draft").booleanValue());
    }
    @Test void anExistingDraftIsReusedWithoutAnotherPost() {
        wireMock.stubFor(get(urlPathEqualTo(PRS)).willReturn(json(draftList(true))));
        assertEquals(Boolean.TRUE,sink.open(REPO,draftRequest()).draft());wireMock.verify(0,postRequestedFor(urlEqualTo(PRS)));
    }
    @Test void anExistingRegularRequestCannotSatisfyDraftDelivery() {
        wireMock.stubFor(get(urlPathEqualTo(PRS)).willReturn(json(draftList(false))));
        assertEquals("draft_pr_not_observed",assertThrows(PullRequestSink.DeliveryUnavailable.class,()->sink.open(REPO,draftRequest())).getMessage());
        wireMock.verify(0,postRequestedFor(urlEqualTo(PRS)));
    }
    @Test void unknownExistingDraftStateCannotAuthorizeDelivery() {
        wireMock.stubFor(get(urlPathEqualTo(PRS)).willReturn(json(draftList(null))));
        assertThrows(PullRequestSink.DeliveryUnavailable.class,()->sink.open(REPO,draftRequest()));wireMock.verify(0,postRequestedFor(urlEqualTo(PRS)));
    }
    @Test void aRegularCreateResponseCannotBeReportedAsDraft() {
        noExistingPullRequest();wireMock.stubFor(post(urlEqualTo(PRS)).willReturn(json(draftResponse(false))));
        assertThrows(PullRequestSink.DeliveryUnavailable.class,()->sink.open(REPO,draftRequest()));wireMock.verify(1,postRequestedFor(urlEqualTo(PRS)));
    }
    @Test void malformedDraftStateStaysUnknown() {
        wireMock.stubFor(get(urlPathEqualTo(PRS)).willReturn(json(draftList("true"))));
        org.junit.jupiter.api.Assertions.assertNull(sink.findByHead(REPO,"spire/TEST-prepared","main").orElseThrow().draft());
    }
    @Test void duplicateRecoveryCannotClaimARegularRequestAsDraft() {
        wireMock.stubFor(get(urlPathEqualTo(PRS)).inScenario("TEST-draft-race").whenScenarioStateIs("Started")
                .willSetStateTo("TEST-existing").willReturn(json("{\"values\":[]}")));
        wireMock.stubFor(get(urlPathEqualTo(PRS)).inScenario("TEST-draft-race").whenScenarioStateIs("TEST-existing").willReturn(json(draftList(false))));
        wireMock.stubFor(post(urlEqualTo(PRS)).willReturn(aResponse().withStatus(409).withBody("TEST duplicate request")));
        assertThrows(PullRequestSink.DeliveryUnavailable.class,()->sink.open(REPO,draftRequest()));
        wireMock.verify(2,getRequestedFor(urlPathEqualTo(PRS)));wireMock.verify(1,postRequestedFor(urlEqualTo(PRS)));
    }
}
