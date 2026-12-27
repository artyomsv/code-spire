package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.PullRequestLander.Block;
import dev.codespire.contract.port.PullRequestLander.BlockRule;
import dev.codespire.contract.port.ReviewThreads;
import dev.codespire.contract.scm.OpenReviewThread;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.work.ResolveGate;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.orchestrator.provider.ReviewThreadClients;
import dev.codespire.orchestrator.provider.ScmProvider;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import org.junit.jupiter.api.*;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Who may write on the threads a land approval listed, and what a lost answer, a stop or a second instance leaves behind
 * (artyomsv/code-spire#655). The setup is {@link WorkLandThreadsIT}'s.
 */
@QuarkusTest
@TestSecurity(user="TEST-land-admin",roles="spire-admin")
class WorkLandThreadClaimIT extends WorkLandThreadsFixture {

    /** One open thread of the bot whose reply runs {@code onReply}, for what happens between two writes. */
    private static class StoppedInBetween implements ReviewThreads {
        private final OpenReviewThread thread=new OpenReviewThread("TEST-thread","7001",null,"docs/TEST.md",3,BOT,
                List.of(new OpenReviewThread.Comment(BOT,"TEST-comment")));
        private final Runnable onReply;
        private String said="";
        private int resolves;
        StoppedInBetween(Runnable onReply) {this.onReply=onReply;}
        @Override public Snapshot read() {return new Snapshot(List.of(thread),Map.of());}
        @Override public Optional<OpenReviewThread> again(OpenReviewThread asked) {
            // With the finding still in it: a thread that holds nothing but a land's own reply is never resolved.
            return Optional.of(new OpenReviewThread(thread.id(),thread.ref(),null,thread.path(),3,BOT,
                    List.of(new OpenReviewThread.Comment(BOT,"TEST-comment"),new OpenReviewThread.Comment(BOT,said))));
        }
        @Override public void reply(OpenReviewThread asked,String bodyMd) {said=bodyMd;onReply.run();}
        @Override public void resolve(OpenReviewThread asked) {resolves++;}
    }
    /** The sweep's threads come from {@code threads}; {@link ReviewThreadClients} has one method, so this covers every path. */
    private static void threadsFrom(java.util.function.Supplier<ReviewThreads> threads) {
        QuarkusMock.installMockForType(new ReviewThreadClients() {
            @Override public Optional<ReviewThreads> of(ScmProvider provider,RepoRef repo,long pullRequest) {return Optional.of(threads.get());}
        },ReviewThreadClients.class);
    }

    @Test void aStopBetweenTheReplyAndTheResolveLeavesTheThreadOpen() throws Exception {
        String id=approved();openAt(HEAD,"clean",null);
        StoppedInBetween threads=new StoppedInBetween(()->assertEquals(200,control.stopLand(
                new WorkItemControl.LandRequest(id,store.history(id).size(),"TEST-land-admin","TEST-stop during the threads")).status()));
        threadsFrom(()->threads);
        land.drain();
        assertFalse(threads.said.isEmpty(),"the reply was sent before the stop");
        assertEquals(0,threads.resolves);assertEquals(0,merges());assertEquals("refused",effect(id,"state"));
    }
    @Test void aSourceDisabledBetweenTheReplyAndTheResolveLeavesTheThreadOpen() throws Exception {
        clockAt(Instant.now());
        String id=approved();openAt(HEAD,"clean",null);
        StoppedInBetween threads=new StoppedInBetween(()->assertDoesNotThrow(
                ()->execute("UPDATE work_source SET enabled=false,revision=revision+1 WHERE id=?",source)));
        threadsFrom(()->threads);
        land.drain();
        assertFalse(threads.said.isEmpty(),"the reply was sent before the source was disabled");
        assertEquals(0,threads.resolves);assertEquals(0,merges());
        land.drain();
        assertEquals(0,threads.resolves);assertEquals(0,merges());handed(id,"land_policy_changed");
    }
    /** This pass finds nothing to write, so only the settle itself can see that another pass has the threads by now. */
    @Test void aPassThatLostItsClaimDoesNotSettleTheThreads() throws Exception {
        clockAt(Instant.now());
        String id=approved();openAt(HEAD,"clean",null);
        threadsFrom(()->new StoppedInBetween(()->{}) {
            @Override public Snapshot read() {
                assertDoesNotThrow(()->execute("UPDATE work_land_effect SET threads_claim=gen_random_uuid() WHERE work_item_id=?",id));
                return new Snapshot(List.of(),Map.of());
            }
        });
        land.drain();
        assertNull(effect(id,"threads_settled_at"));assertNotNull(effect(id,"threads_claim"),"the other pass keeps its claim");
        assertEquals(0,merges());
    }
    /** A list that cannot be read resolves nothing, and stops neither the page, nor the approval, nor the land. */
    @Test void anUnreadableListResolvesNothingAndTheLandGoesOn() throws Exception {
        String id=atLandGate();openAt(HEAD,"clean",null);
        execute("UPDATE work_item_gate SET land_threads='TEST'::bytea WHERE work_item_id=?",id);
        assertNull(resource.get(id).land().threads());
        approve(id);
        assertEquals(1,count("SELECT count(*) FROM work_land_effect WHERE work_item_id=? AND land_threads='TEST'::bytea",id));
        land.drain();
        assertEquals(0,replies());assertEquals(0,resolves());assertEquals(1,merges());landed(id);
        assertNull(resource.get(id).land().threads());
    }
    @Test void threadsThatAnotherInstanceAnswersAreLeftToIt() throws Exception {
        clockAt(Instant.now());
        String id=approved();openAt(HEAD,"clean",null);
        execute("UPDATE work_land_effect SET threads_claim=gen_random_uuid(),threads_claimed_until=now()+interval '2 minutes' WHERE work_item_id=?",id);
        land.drain();
        assertEquals(0,replies());assertEquals(0,resolves());assertEquals(0,merges());
        // That instance died: its claim ends, and the threads are free again.
        now.set(now.get().plus(Duration.ofMinutes(10)));
        land.drain();
        assertEquals(1,replies());assertEquals(1,resolves());assertEquals(1,merges());landed(id);
    }
    @Test void anEarlierAttemptsReplyDoesNotAnswerThePersonBeforeIt() throws Exception {
        threadSaid(comment(BOT,"TEST-comment"),comment(PERSON,"TEST-objection"),comment(BOT,"TEST-reply <!-- land-thread:TEST-earlier -->"));
        String id=approved();openAt(HEAD,"clean",null);
        land.drain();
        assertEquals(0,replies());assertEquals(0,resolves());assertEquals(1,merges());landed(id);
    }
    @Test void aPersonWhoSpeaksAfterTheReplyKeepsTheThread() throws Exception {
        String id=approved();openAt(HEAD,"clean",null);
        nowSays("7001",comment(BOT,"TEST-reply "+markOf(id)),comment(PERSON,"TEST-objection"));
        land.drain();
        assertEquals(1,replies());assertEquals(0,resolves());landed(id);
    }
    @Test void aThreadThatDoesNotShowTheReplyIsNotResolved() throws Exception {
        String id=approved();openAt(HEAD,"clean",null);
        nowSays("7001",comment(BOT,"TEST-comment"));
        land.drain();
        assertEquals(1,replies());assertEquals(0,resolves());waitsForItsThreads(id);
    }
    /** GitHub resolved the thread and its answer was lost: the next pass finds it resolved by the bot, and records it. */
    @Test void aResolveWhoseAnswerWasLostIsRecordedByTheNextPass() throws Exception {
        clockAt(Instant.now());
        String id=approved();openAt(HEAD,"clean",null);
        forge.stubFor(resolveOf("7001").willReturn(aResponse().withStatus(502)));
        land.drain();
        waitsForItsThreads(id);assertEquals(0,resource.get(id).land().threadsResolved());
        threadsAre(resolved("7001",BOT));
        now.set(now.get().plus(Duration.ofSeconds(61)));
        land.drain();
        assertEquals(1,replies());assertEquals(1,resolves(),"it is not resolved again");
        assertEquals(1,resource.get(id).land().threadsResolved());landed(id);
    }
    @Test void aThreadThatAPersonResolvedIsNotCountedAsTheLands() throws Exception {
        threadsAre(resolved("7001",PERSON));
        String id=approved();openAt(HEAD,"clean",null);
        land.drain();
        assertEquals(0,replies());assertEquals(0,resource.get(id).land().threadsResolved());landed(id);
    }
    @Test void aReviewerAccountThatCannotBeReadHoldsTheMergeAndIsTriedAgain() throws Exception {
        String id=approved();openAt(HEAD,"clean",null);
        threadsFrom(()->{throw new IllegalStateException("TEST-unreadable account");});
        land.drain();
        waitsForItsThreads(id);assertNotNull(effect(id,"threads_failing_since"));assertNull(effect(id,"threads_claim"),"a later pass may take them");
    }
    @Test void theLastWaitEndsWithTheBoundAndNotAfterIt() throws Exception {
        clockAt(Instant.now());
        String id=approved();openAt(HEAD,"clean",null);graphqlIsDown();
        Instant first=now.get();
        land.drain();
        now.set(first.plus(WorkLandThreadStep.BOUND).minusSeconds(30));
        land.drain();waitsForItsThreads(id);
        now.set(first.plus(WorkLandThreadStep.BOUND).plusSeconds(1));
        land.drain();
        assertEquals(1,merges());landed(id);
    }
    /** Only the dashboard shows the list, so an approval given on the pull request covers none of it. */
    @Test void anApprovalFromAPullRequestReviewResolvesNoThread() throws Exception {
        String id=atLandGate();openAt(HEAD,"clean",null);
        assertEquals(List.of(LISTED),resource.get(id).land().threads());
        WorkGate gate=store.load(id).gate();
        var outcome=transitions.answer(new ResolveGate(gate.id(),gate.version(),"TEST-pr-review",true,null,PERSON,
                ResolveGate.Channel.PR_REVIEW,gate.generation(),gate.artifact()));
        assertEquals(200,outcome.status(),outcome.reason());
        assertNull(resource.get(id).land().threads());
        land.drain();
        assertEquals(0,replies());assertEquals(0,resolves());assertEquals(1,merges());landed(id);
    }
    @Test void theStoredListsNameNoPlaceInPlainText() throws Exception {
        String id=approved();
        for(String table:List.of("work_item_gate","work_land_effect"))
            assertEquals(1,count("SELECT count(*) FROM "+table+" WHERE work_item_id=? AND land_threads IS NOT NULL"
                    +" AND position('TEST.md' in encode(land_threads,'escape'))=0",id),table);
        assertEquals(List.of(LISTED),resource.get(id).land().threads());
    }
    @Test void aSeverityNoReviewStoresGivesNoList() throws Exception {
        atLandGate();
        execute("UPDATE review_status SET findings_json='[{\"sev\":\"TEST-unknown\",\"loc\":\"docs/TEST.md:3\"}]' WHERE review_id=?",review);
        assertNull(landThreads.of(review,HEAD));
    }
    /** The rule comes from the review's repository; without one, a default could call a blocking finding harmless. */
    @Test void aRuleThatCannotBeReadGivesNoList() throws Exception {
        atLandGate();
        execute("UPDATE review_status SET repository_id=NULL WHERE review_id=?",review);
        assertNull(landThreads.of(review,HEAD));
    }
    @Test void aCheckTimeoutNamesTheRulesThatHoldTheMergeToo() throws Exception {
        clockAt(Instant.now());
        threadSaid(comment(BOT,"TEST-comment"),comment(PERSON,"TEST-objection"));
        String id=approved();openAt(HEAD,"blocked","pending");branchRequiresResolvedThreads();
        land.drain();assertEquals("waiting_checks",effect(id,"state"));
        now.set(now.get().plus(WorkLandSweep.CHECKS_TIMEOUT).plusSeconds(1));
        land.drain();
        handed(id,"land_checks_timeout");
        List<Block> found=resource.get(id).land().blocks().found();
        assertTrue(found.stream().anyMatch(block->block.rule()==BlockRule.UNRESOLVED_THREADS && block.required()),found.toString());
    }
}
