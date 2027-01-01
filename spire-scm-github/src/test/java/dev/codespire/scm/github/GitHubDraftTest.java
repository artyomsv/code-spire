package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.port.PullRequestSink;
import dev.codespire.contract.scm.PullRequestRef;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GitHubDraftTest extends GitHubPullRequestFixture {
    private String draftResponse(Object state) {
        var json=new ObjectMapper();var node=json.createObjectNode();node.put("number",901).put("html_url","https://forge.example.test/TEST-pull/901");
        if(state!=null)node.set("draft",json.valueToTree(state));return node.toString();
    }
    private String draftList(Object state) { return "["+draftResponse(state)+"]"; }
    private PullRequestSink.NewPullRequest draftRequest() {
        return new PullRequestSink.NewPullRequest("spire/TEST-prepared","main","TEST prepared work","TEST tracker references",true);
    }
    @Test void requestsTheNativeDraftState() throws Exception {
        assertTrue(sink.supportsDrafts());noExistingPullRequest();
        wireMock.stubFor(post(urlEqualTo(PULLS)).willReturn(json(draftResponse(true))));
        assertEquals(Boolean.TRUE,sink.open(REPO,draftRequest()).draft());
        var sent=new ObjectMapper().readTree(wireMock.findAll(postRequestedFor(urlEqualTo(PULLS))).getFirst().getBodyAsString());
        assertTrue(sent.path("draft").isBoolean());assertTrue(sent.path("draft").booleanValue());
    }
    @Test void regularDeliveryDoesNotAcquireDraftSemantics() throws Exception {
        noExistingPullRequest();wireMock.stubFor(post(urlEqualTo(PULLS)).willReturn(json(draftResponse(false))));
        assertEquals(Boolean.FALSE,sink.open(REPO,draftRequest().withDraft(false)).draft());
        var sent=new ObjectMapper().readTree(wireMock.findAll(postRequestedFor(urlEqualTo(PULLS))).getFirst().getBodyAsString());
        assertTrue(sent.path("draft").isBoolean());org.junit.jupiter.api.Assertions.assertFalse(sent.path("draft").booleanValue());
    }
    @Test void anExistingDraftIsReusedWithoutAnotherPost() {
        wireMock.stubFor(get(urlPathEqualTo(PULLS)).willReturn(json(draftList(true))));
        assertEquals(Boolean.TRUE,sink.open(REPO,draftRequest()).draft());wireMock.verify(0,postRequestedFor(urlEqualTo(PULLS)));
    }
    @Test void anExistingRegularRequestCannotSatisfyDraftDelivery() {
        wireMock.stubFor(get(urlPathEqualTo(PULLS)).willReturn(json(draftList(false))));
        assertEquals("draft_pr_not_observed",assertThrows(PullRequestSink.DeliveryUnavailable.class,()->sink.open(REPO,draftRequest())).getMessage());
        wireMock.verify(0,postRequestedFor(urlEqualTo(PULLS)));
    }
    @Test void unknownExistingDraftStateCannotAuthorizeDelivery() {
        wireMock.stubFor(get(urlPathEqualTo(PULLS)).willReturn(json(draftList(null))));
        assertThrows(PullRequestSink.DeliveryUnavailable.class,()->sink.open(REPO,draftRequest()));wireMock.verify(0,postRequestedFor(urlEqualTo(PULLS)));
    }
    @Test void aRegularCreateResponseCannotBeReportedAsDraft() {
        noExistingPullRequest();wireMock.stubFor(post(urlEqualTo(PULLS)).willReturn(json(draftResponse(false))));
        assertThrows(PullRequestSink.DeliveryUnavailable.class,()->sink.open(REPO,draftRequest()));wireMock.verify(1,postRequestedFor(urlEqualTo(PULLS)));
    }
    @Test void malformedDraftStateStaysUnknown() {
        wireMock.stubFor(get(urlPathEqualTo(PULLS)).willReturn(json(draftList("true"))));
        org.junit.jupiter.api.Assertions.assertNull(sink.findByHead(REPO,"spire/TEST-prepared","main").orElseThrow().draft());
    }
    @Test void duplicateRecoveryCannotClaimARegularRequestAsDraft() {
        wireMock.stubFor(get(urlPathEqualTo(PULLS)).inScenario("TEST-draft-race").whenScenarioStateIs("Started")
                .willSetStateTo("TEST-existing").willReturn(json("[]")));
        wireMock.stubFor(get(urlPathEqualTo(PULLS)).inScenario("TEST-draft-race").whenScenarioStateIs("TEST-existing").willReturn(json(draftList(false))));
        wireMock.stubFor(post(urlEqualTo(PULLS)).willReturn(aResponse().withStatus(409).withBody("TEST duplicate request")));
        assertThrows(PullRequestSink.DeliveryUnavailable.class,()->sink.open(REPO,draftRequest()));
        wireMock.verify(2,getRequestedFor(urlPathEqualTo(PULLS)));wireMock.verify(1,postRequestedFor(urlEqualTo(PULLS)));
    }

    /** A draft the factory opened is marked ready by GitHub's GraphQL mutation, keyed by its node id. */
    @Test
    void aDraftIsMarkedReadyForReview() {
        wireMock.stubFor(get(urlEqualTo(PULLS + "/42")).willReturn(json(
                "{\"number\": 42, \"html_url\": \"https://github.com/acme/app/pull/42\", \"draft\": true, \"node_id\": \"TEST-node-42\", \"state\": \"open\"}")));
        wireMock.stubFor(post(urlEqualTo("/graphql")).willReturn(json(
                "{\"data\": {\"markPullRequestReadyForReview\": {\"pullRequest\": {\"isDraft\": false}}}}")));

        PullRequestRef ready = sink.markReady(REPO, new PullRequestRef(42, "https://github.com/acme/app/pull/42", true));

        assertEquals(Boolean.FALSE, ready.draft());
        assertEquals(42L, ready.number());
        wireMock.verify(postRequestedFor(urlEqualTo("/graphql"))
                .withRequestBody(com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath("$.variables.id", equalTo("TEST-node-42")))
                .withRequestBody(com.github.tomakehurst.wiremock.client.WireMock.containing("markPullRequestReadyForReview")));
    }

    /** Idempotent: a pull request that is already ready is answered with no write. */
    @Test
    void aPullRequestAlreadyReadyIsNotWrittenTo() {
        wireMock.stubFor(get(urlEqualTo(PULLS + "/42")).willReturn(json(
                "{\"number\": 42, \"html_url\": \"https://github.com/acme/app/pull/42\", \"draft\": false, \"node_id\": \"TEST-node-42\", \"state\": \"open\"}")));

        PullRequestRef ready = sink.markReady(REPO, new PullRequestRef(42, "https://github.com/acme/app/pull/42", true));

        assertEquals(Boolean.FALSE, ready.draft());
        wireMock.verify(0, postRequestedFor(urlEqualTo("/graphql")));
    }

    /** A mutation that answers a pull request still in draft did not do its job, and says so. */
    @Test
    void aPullRequestStillInDraftAfterTheMutationIsRefused() {
        wireMock.stubFor(get(urlEqualTo(PULLS + "/42")).willReturn(json(
                "{\"number\": 42, \"html_url\": \"https://github.com/acme/app/pull/42\", \"draft\": true, \"node_id\": \"TEST-node-42\", \"state\": \"open\"}")));
        wireMock.stubFor(post(urlEqualTo("/graphql")).willReturn(json(
                "{\"data\": {\"markPullRequestReadyForReview\": {\"pullRequest\": {\"isDraft\": true}}}}")));

        PullRequestSink.DeliveryUnavailable refused = assertThrows(PullRequestSink.DeliveryUnavailable.class,
                () -> sink.markReady(REPO, new PullRequestRef(42, "https://github.com/acme/app/pull/42", true)));
        assertEquals("ready_for_review_not_observed", refused.getMessage());
    }

    /** A closed pull request is refused before any write: the mutation would fail on every attempt. */
    @Test
    void aClosedPullRequestIsRefusedWithoutAWrite() {
        wireMock.stubFor(get(urlEqualTo(PULLS + "/42")).willReturn(json(
                "{\"number\": 42, \"html_url\": \"https://github.com/acme/app/pull/42\", \"draft\": true, \"node_id\": \"TEST-node-42\", \"state\": \"closed\"}")));

        PullRequestSink.DeliveryUnavailable refused = assertThrows(PullRequestSink.DeliveryUnavailable.class,
                () -> sink.markReady(REPO, new PullRequestRef(42, "https://github.com/acme/app/pull/42", true)));

        assertEquals("review_pr_not_open", refused.getMessage());
        wireMock.verify(0, postRequestedFor(urlEqualTo("/graphql")));
    }
}
