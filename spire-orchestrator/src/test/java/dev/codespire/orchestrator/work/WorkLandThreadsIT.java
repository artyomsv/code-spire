package dev.codespire.orchestrator.work;

import com.github.tomakehurst.wiremock.stubbing.Scenario;
import dev.codespire.contract.port.PullRequestLander.Block;
import dev.codespire.contract.port.PullRequestLander.BlockItem;
import dev.codespire.contract.port.PullRequestLander.BlockRule;
import dev.codespire.contract.port.PullRequestLander.MergeBlocks;
import dev.codespire.contract.review.*;
import dev.codespire.contract.scm.ThreadRef;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.orchestrator.provider.ProviderInput;
import dev.codespire.orchestrator.readmodel.LandThreads;
import dev.codespire.orchestrator.readmodel.LandThreads.Listed;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.readmodel.ReviewThreadView;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.*;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * A land approval resolves the reviewer's open threads it listed, and only those, before the merge; a merge GitHub still
 * blocks is handed over with the rule (artyomsv/code-spire#655). The gate, the approval, the sweep, the reviewer's client
 * and the GitHub lander are production; GitHub is the fixture's WireMock.
 */
@QuarkusTest
@TestSecurity(user="TEST-land-admin",roles="spire-admin")
class WorkLandThreadsIT extends WorkLandFixture {
    static final String BOT="900777",PERSON="900123",LINK="https://forge.example.test/TEST-pull/901#7001";
    static final Listed LISTED=new Listed("7001","docs/TEST.md:3","MAJOR",false);
    @Inject ReviewThreadView reviewThreads;
    @Inject LandThreads landThreads;

    static Finding at(int line,Severity severity) {return new Finding("docs/TEST.md",new LineRange(line,line),severity,"TEST-finding",null);}

    @BeforeEach void aFindingThatDoesNotBlock() {
        reviewFindings=List.of(at(3,Severity.MAJOR));
        providers.update(reviewer,new ProviderInput("TEST-reviewer-"+UUID.randomUUID(),"github",forge.baseUrl(),"bearer",null,"TEST-reviewer-secret",
                BOT,true,List.of(),"TEST-reviewer",null,"REVIEWER"));
        forge.stubFor(post(urlPathEqualTo("/graphql")).withRequestBody(containing("resolvedBy")).willReturn(okJson(page(
                "{\"id\":\"RT_7001\",\"isResolved\":false,\"resolvedBy\":null,\"comments\":{\"nodes\":[{\"databaseId\":7001}]}}"))));
        forge.stubFor(post(urlPathEqualTo("/graphql")).withRequestBody(containing("resolveReviewThread")).willReturn(okJson("{\"data\":{}}")));
        forge.stubFor(post(urlPathEqualTo(pulls()+"/comments/7001/replies")).willReturn(aResponse().withStatus(201).withBody("{\"id\":7002}")));
        threadSaid(BOT);
        branchAt(HEAD,204);merge(merged());
    }
    /** The thread is recorded for its finding before the item observes the review, as the posting of a review does. */
    @Override void reviewResult(String id) {
        super.reviewResult(id);
        int ref=7001;
        for(Finding finding:reviewFindings){reviewThreads.markFindingThread(review,new ThreadRef(""+ref),finding.path(),finding.range().startLine());ref+=2;}
    }
    /** Two findings, each with an open thread of the bot: 7001 on line 3 and 7003 on line 5. */
    void twoThreads() {
        reviewFindings=List.of(at(3,Severity.MAJOR),at(5,Severity.MAJOR));
        String said="\"recent\":{\"nodes\":[{\"body\":\"TEST-comment\",\"author\":{\"databaseId\":"+BOT+"}}]}}";
        String open=String.join(",",List.of(7001,7003).stream().map(ref->"{\"isResolved\":false,\"path\":\"docs/TEST.md\",\"line\":3,\"opened\":{\"nodes\":[{\"databaseId\":"
                +ref+",\"url\":\""+LINK+"\",\"author\":{\"databaseId\":"+BOT+"}}]},"+said).toList());
        forge.stubFor(post(urlPathEqualTo("/graphql")).withRequestBody(containing("opened:comments")).willReturn(okJson(page(open))));
        String nodes=String.join(",",List.of(7001,7003).stream().map(ref->"{\"id\":\"RT_"+ref+"\",\"isResolved\":false,\"resolvedBy\":null,\"comments\":{\"nodes\":[{\"databaseId\":"+ref+"}]}}").toList());
        forge.stubFor(post(urlPathEqualTo("/graphql")).withRequestBody(containing("resolvedBy")).willReturn(okJson(page(nodes))));
        forge.stubFor(post(urlPathEqualTo(pulls()+"/comments/7003/replies")).willReturn(aResponse().withStatus(201).withBody("{\"id\":7004}")));
    }
    int resolves(String thread) {
        return forge.countRequestsMatching(postRequestedFor(urlPathEqualTo("/graphql")).withRequestBody(containing("resolveReviewThread"))
                .withRequestBody(containing(thread)).build()).getCount();
    }
    static String page(String nodes) {
        return "{\"data\":{\"repository\":{\"pullRequest\":{\"reviewThreads\":{\"pageInfo\":{\"hasNextPage\":false,\"endCursor\":null},\"nodes\":["+nodes+"]}}}}}";
    }
    /** The open thread, opened by the bot, with one comment by each of {@code authors} at its end. */
    void threadSaid(String... authors) {
        String recent=String.join(",",Arrays.stream(authors).map(author->"{\"body\":\"TEST-comment\",\"author\":{\"databaseId\":"+author+"}}").toList());
        forge.stubFor(post(urlPathEqualTo("/graphql")).withRequestBody(containing("opened:comments")).willReturn(okJson(page(
                "{\"isResolved\":false,\"path\":\"docs/TEST.md\",\"line\":3,\"opened\":{\"nodes\":[{\"databaseId\":7001,\"url\":\""+LINK
                        +"\",\"author\":{\"databaseId\":"+BOT+"}}]},\"recent\":{\"nodes\":["+recent+"]}}"))));
    }
    /** Now, with a part of a microsecond that the database rounds up: the tests that reach a bound exactly start here. */
    static Instant roundedUpWhenStored() {return Instant.now().truncatedTo(ChronoUnit.MICROS).plusNanos(900);}
    void branchRequiresResolvedThreads() {
        forge.stubFor(get(urlPathEqualTo("/repos/"+scope+"/rules/branches/main")).willReturn(okJson(
                "[{\"type\":\"pull_request\",\"parameters\":{\"required_approving_review_count\":0,\"require_code_owner_review\":false,\"required_review_thread_resolution\":true}}]")));
        forge.stubFor(get(urlPathEqualTo("/repos/"+scope+"/branches/main")).willReturn(okJson("{\"protected\":true}")));
    }
    int replies() {return forge.countRequestsMatching(postRequestedFor(urlPathEqualTo(pulls()+"/comments/7001/replies")).build()).getCount();}
    int resolves() {return forge.countRequestsMatching(postRequestedFor(urlPathEqualTo("/graphql")).withRequestBody(containing("resolveReviewThread")).build()).getCount();}

    @Test void theDecisionListsTheThreadAndOnlyAnApprovalResolvesIt() throws Exception {
        String id=atLandGate();openAt(HEAD,"clean",null);
        assertEquals(List.of(LISTED),resource.get(id).land().threads());
        land.drain();
        assertEquals(0,replies());assertEquals(0,resolves(),"nothing is resolved before the approval");

        approve(id);land.drain();

        forge.verify(1,postRequestedFor(urlPathEqualTo(pulls()+"/comments/7001/replies"))
                .withHeader("Authorization",equalTo("Bearer TEST-reviewer-secret")).withRequestBody(containing("A major finding does not block approval")));
        assertEquals(1,resolves());assertEquals(1,merges());landed(id);
        assertEquals(1,resource.get(id).land().threadsResolved());
        // The review keeps its finding: open, neither declined nor taken off a list.
        assertEquals(List.of(LISTED),landThreads.of(review,HEAD));
        assertEquals(0,count("SELECT count(*) FROM review_event WHERE review_id=? AND type LIKE '%Declined%'",review));
    }
    @Test void theThreadIsResolvedBeforeTheMergeWhenGitHubBlocksOnIt() throws Exception {
        String id=approved();openAt(HEAD,"blocked",null);
        forge.stubFor(get(urlPathEqualTo(pulls())).inScenario("TEST-threads").whenScenarioStateIs(Scenario.STARTED).willReturn(okJson(pullJson("open",false,HEAD,"blocked",null))));
        forge.stubFor(post(urlPathEqualTo("/graphql")).withRequestBody(containing("resolveReviewThread")).inScenario("TEST-threads")
                .willReturn(okJson("{\"data\":{}}")).willSetStateTo("TEST-resolved"));
        forge.stubFor(get(urlPathEqualTo(pulls())).inScenario("TEST-threads").whenScenarioStateIs("TEST-resolved").willReturn(okJson(pullJson("open",false,HEAD,"clean",null))));
        land.drain();
        assertEquals(1,resolves());assertEquals(1,merges());landed(id);
    }
    @Test void aBlockedStateRightAfterAResolveIsReadAgainBeforeItIsHandedOver() throws Exception {
        clockAt(Instant.now());
        String id=approved();openAt(HEAD,"blocked",null);branchRequiresResolvedThreads();
        land.drain();
        assertEquals("checking",effect(id,"state").replace("pending","checking"));assertEquals(1,resolves());
        now.set(now.get().plus(Duration.ofSeconds(61)));
        land.drain();
        handed(id,"land_blocked");assertEquals(1,replies(),"the thread is answered once");assertEquals(0,merges());
    }
    @Test void aPersonsLastWordKeepsTheThreadAndTheHandOverNamesIt() throws Exception {
        threadSaid(BOT,PERSON);
        String id=approved();openAt(HEAD,"blocked",null);branchRequiresResolvedThreads();
        land.drain();
        handed(id,"land_blocked");
        assertEquals(0,replies());assertEquals(0,resolves());assertEquals(0,merges());
        MergeBlocks blocks=resource.get(id).land().blocks();
        assertTrue(blocks.found().contains(new Block(BlockRule.UNRESOLVED_THREADS,true,1,null,List.of(new BlockItem("docs/TEST.md:3",LINK)))),blocks.toString());
    }
    @Test void aBlockNobodyCanReadIsSaidToBeUnread() throws Exception {
        String id=atLandGate();execute("UPDATE work_item_gate SET land_threads=NULL WHERE work_item_id=?",id);
        approve(id);openAt(HEAD,"blocked",null);
        forge.stubFor(post(urlPathEqualTo("/graphql")).willReturn(aResponse().withStatus(502)));
        land.drain();
        handed(id,"land_blocked");
        MergeBlocks blocks=resource.get(id).land().blocks();
        assertEquals(List.of(),blocks.found());
        assertTrue(blocks.unread().containsAll(List.of(BlockRule.BRANCH_RULES,BlockRule.UNRESOLVED_THREADS,BlockRule.MISSING_APPROVAL)),blocks.toString());
    }
    @Test void aDecisionThatRecordedNoListResolvesNothing() throws Exception {
        String id=atLandGate();execute("UPDATE work_item_gate SET land_threads=NULL WHERE work_item_id=?",id);
        assertNull(resource.get(id).land().threads());
        approve(id);openAt(HEAD,"clean",null);land.drain();
        assertEquals(0,replies());assertEquals(0,resolves());landed(id);
    }
    @Test void aThreadWhoseFindingBlocksByNowStaysOpen() throws Exception {
        String id=atLandGate();
        // Two findings share the line: the open counts keep only the first, so the blocker is the one that must be seen.
        ReviewResult again=new ReviewResult(List.of(at(3,Severity.MAJOR),at(3,Severity.BLOCKER)),"TEST again",ModelUsage.of("TEST-review-model",1,1),false,false);
        reviews.recordOutcome(review,again,ReviewProjection.STAGE_DONE);
        assertEquals(List.of(),landThreads.of(review,HEAD));
        approve(id);openAt(HEAD,"clean",null);land.drain();
        assertEquals(0,replies());assertEquals(0,resolves());
    }
    @Test void aReviewOfAnotherHeadOrAnUnreadableOneGivesNoList() throws Exception {
        atLandGate();
        assertNull(landThreads.of(review,MOVED));
        execute("UPDATE review_status SET open_findings_json='TEST-not-json' WHERE review_id=?",review);
        assertNull(landThreads.of(review,HEAD));
    }
    @Test void aFaultHoldsTheMergeBackForAWhileOnly() throws Exception {
        clockAt(roundedUpWhenStored());
        String id=approved();openAt(HEAD,"clean",null);
        forge.stubFor(post(urlPathEqualTo("/graphql")).willReturn(aResponse().withStatus(502)));
        land.drain();
        assertEquals(0,merges());assertEquals("land_read_failed",effect(id,"reason"));
        now.set(now.get().plus(WorkLandSweep.THREADS_BOUND));
        land.drain();
        assertEquals(1,merges());landed(id);
    }
    /** GitHub refuses a GraphQL write with HTTP 200. */
    @Test void aRefusedThreadStopsNeitherTheOthersNorTheMerge() throws Exception {
        twoThreads();
        String id=approved();openAt(HEAD,"clean",null);
        forge.stubFor(post(urlPathEqualTo("/graphql")).withRequestBody(containing("resolveReviewThread")).withRequestBody(containing("RT_7001"))
                .willReturn(okJson("{\"errors\":[{\"type\":\"FORBIDDEN\"}]}")));
        land.drain();
        assertEquals(1,resolves("RT_7001"));assertEquals(1,resolves("RT_7003"));
        assertEquals(1,resource.get(id).land().threadsResolved());
        assertEquals(1,merges());landed(id);
    }
    @Test void aFaultOnOneThreadHoldsTheMergeAndNotTheOtherThread() throws Exception {
        twoThreads();
        String id=approved();openAt(HEAD,"clean",null);
        forge.stubFor(post(urlPathEqualTo(pulls()+"/comments/7001/replies")).willReturn(aResponse().withStatus(502)));
        land.drain();
        assertEquals(0,resolves("RT_7001"));assertEquals(1,resolves("RT_7003"));
        assertEquals(0,merges());assertEquals("land_read_failed",effect(id,"reason"));
    }
    @Test void anOutageBeforeItDoesNotShortenTheWaitForTheThreads() throws Exception {
        clockAt(roundedUpWhenStored());
        String id=approved();
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(aResponse().withStatus(502)));
        land.drain();assertNotNull(effect(id,"failing_since"));
        now.set(now.get().plus(WorkLandSweep.THREADS_BOUND).plusSeconds(60));
        openAt(HEAD,"clean",null);
        forge.stubFor(post(urlPathEqualTo("/graphql")).willReturn(aResponse().withStatus(502)));
        land.drain();
        assertEquals(0,merges(),"the threads failed for the first time");assertEquals("land_read_failed",effect(id,"reason"));
        now.set(now.get().plus(WorkLandSweep.THREADS_BOUND));
        land.drain();
        assertEquals(1,merges());landed(id);
    }
    @Test void anApprovalThatNoLongerStandsResolvesNothing() throws Exception {
        String id=approved();openAt(HEAD,"clean",null);
        ticketLabels(61);
        land.drain();
        handed(id,"land_policy_changed");
        assertEquals(0,replies());assertEquals(0,resolves());assertEquals(0,merges());
    }
    @Test void aThreadThatALandResolvedIsNotListedAgain() throws Exception {
        clockAt(Instant.now());
        String id=approved();openAt(HEAD,"blocked",null);branchRequiresResolvedThreads();
        land.drain();assertEquals(1,resolves());
        now.set(now.get().plus(Duration.ofSeconds(61)));
        land.drain();handed(id,"land_blocked");
        assertEquals(200,control.retryLand(new WorkItemControl.LandRequest(id,store.history(id).size(),"TEST-land-admin","TEST-retry note")).status());
        assertEquals("OPEN",store.load(id).gate().state());
        assertEquals(List.of(),resource.get(id).land().threads());
        assertEquals(List.of(LISTED),landThreads.of(review,HEAD),"the review still holds the finding open");
    }
    @Test void aThreadWithoutALineIsAtNoPlace() throws Exception {
        atLandGate();
        execute("UPDATE review_status SET findings_json='[{\"sev\":\"warning\",\"loc\":\"docs/TEST.md:0\"}]' WHERE review_id=?",review);
        execute("INSERT INTO review_thread(review_id,thread_ref,is_ours,path,line,is_finding) VALUES (?,'7009',TRUE,'docs/TEST.md',NULL,TRUE)",review);
        assertEquals(List.of(LISTED),landThreads.of(review,HEAD));
    }
    @Test void aNewLandGateListsItsOwnThreads() throws Exception {
        threadSaid(BOT,PERSON);
        String id=approved();openAt(HEAD,"blocked",null);land.drain();handed(id,"land_blocked");
        assertEquals(200,control.retryLand(new WorkItemControl.LandRequest(id,store.history(id).size(),"TEST-land-admin","TEST-retry note")).status());
        WorkGate gate=store.load(id).gate();
        assertEquals("OPEN",gate.state());assertEquals(List.of(LISTED),resource.get(id).land().threads());
    }
}
