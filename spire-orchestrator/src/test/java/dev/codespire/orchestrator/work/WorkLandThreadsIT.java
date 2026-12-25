package dev.codespire.orchestrator.work;

import com.github.tomakehurst.wiremock.stubbing.Scenario;
import dev.codespire.contract.port.PullRequestLander.Block;
import dev.codespire.contract.port.PullRequestLander.BlockItem;
import dev.codespire.contract.port.PullRequestLander.BlockRule;
import dev.codespire.contract.port.PullRequestLander.MergeBlocks;
import dev.codespire.contract.review.*;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import org.junit.jupiter.api.*;
import java.time.Duration;
import java.time.Instant;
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
class WorkLandThreadsIT extends WorkLandThreadsFixture {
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
        forge.stubFor(resolveOf("7001").inScenario("TEST-threads")
                .willReturn(okJson("{\"data\":{\"resolveReviewThread\":{\"thread\":{\"isResolved\":true}}}}")).willSetStateTo("TEST-resolved"));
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
        threadSaid(comment(BOT,"TEST-comment"),comment(PERSON,"TEST-objection"));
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
        graphqlIsDown();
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
        graphqlIsDown();
        land.drain();
        waitsForItsThreads(id);
        now.set(now.get().plus(WorkLandThreadStep.BOUND));
        land.drain();
        assertEquals(1,merges());landed(id);
    }
    /** GitHub refuses a GraphQL write with HTTP 200. */
    @Test void aRefusedThreadStopsNeitherTheOthersNorTheMerge() throws Exception {
        twoThreads();
        String id=approved();openAt(HEAD,"clean",null);
        forge.stubFor(resolveOf("7001").willReturn(okJson("{\"errors\":[{\"type\":\"FORBIDDEN\"}]}")));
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
        waitsForItsThreads(id);
    }
    @Test void anOutageBeforeItDoesNotShortenTheWaitForTheThreads() throws Exception {
        clockAt(roundedUpWhenStored());
        String id=approved();
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(aResponse().withStatus(502)));
        land.drain();assertNotNull(effect(id,"failing_since"));
        now.set(now.get().plus(WorkLandThreadStep.BOUND).plusSeconds(60));
        openAt(HEAD,"clean",null);
        graphqlIsDown();
        land.drain();
        assertEquals(0,merges(),"the threads failed for the first time");assertEquals("land_read_failed",effect(id,"reason"));
        now.set(now.get().plus(WorkLandThreadStep.BOUND));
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
        threadSaid(comment(BOT,"TEST-comment"),comment(PERSON,"TEST-objection"));
        String id=approved();openAt(HEAD,"blocked",null);land.drain();handed(id,"land_blocked");
        assertEquals(200,control.retryLand(new WorkItemControl.LandRequest(id,store.history(id).size(),"TEST-land-admin","TEST-retry note")).status());
        WorkGate gate=store.load(id).gate();
        assertEquals("OPEN",gate.state());assertEquals(List.of(LISTED),resource.get(id).land().threads());
    }
}
