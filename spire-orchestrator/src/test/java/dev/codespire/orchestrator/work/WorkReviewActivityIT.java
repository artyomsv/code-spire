package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.*;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user="TEST-review-fix-admin",roles="spire-admin")
class WorkReviewActivityIT extends WorkReviewFixFixture {
    @Inject WorkActivityConsumer consumer;

    private String id;
    private FactoryActivity activity;

    @BeforeEach void deliveredWithBlockingReview() throws Exception {
        id=delivered(61);
        reviewedAt(id,HEAD,blocker("TEST factory blocker"));
        activity=new FactoryActivity(this,consumer,id);
    }

    @ParameterizedTest @EnumSource(FactoryActivity.Action.class)
    void botLeavesReviewEligibleForItsOriginalFix(FactoryActivity.Action action) throws Exception {
        var before=store.load(id);
        int size=store.history(id).size();
        activity.replay(activity.delivery(action,FactoryActivity.Sender.BOT,1));
        activity.receipts(1,"ignored_bot");
        assertEquals(size,store.history(id).size());
        assertEquals("active",store.load(id).workflowStatus());
        assertEquals(before.progress(),store.load(id).progress());
        assertOriginalFix();
    }

    @Test void botPushHandsReviewToOperatorOnlyOnConfirmedHeadChange() throws Exception {
        openAt(MOVED,"clean","success");
        activity.replay(activity.webhook(FactoryActivity.Webhook.push(MOVED),FactoryActivity.Sender.BOT,1));
        activity.receipts(1,"ignored_bot");
        observer.advance(id);
        handedAtReview(id,"review_fix_head_moved",HEAD);
        assertFalse(store.load(id).progress().reserved());
        assertEquals(0,count("SELECT count(*) FROM work_review_fix WHERE work_item_id=?",id));
    }

    @Test void delayedBotPushCannotHandOverAnUnchangedReview() throws Exception {
        openAt(HEAD,"clean","success");
        int size=store.history(id).size();
        activity.replay(activity.webhook(FactoryActivity.Webhook.push(MOVED),FactoryActivity.Sender.BOT,1));
        activity.receipts(1,"ignored_bot");
        assertEquals(size,store.history(id).size());
        assertOriginalFix();
    }

    private void assertOriginalFix() {
        observer.advance(id);
        var fix=dispatchedFix();
        assertFalse(fix.execution().prompt().contains(FactoryActivity.EXTERNAL));
        var targets=fixResource.get(id).rounds().getFirst().targets();
        assertEquals(List.of("TEST factory blocker"),targets.stream().map(WorkReviewFixPrompt.Target::message).toList());
    }

    @ParameterizedTest @EnumSource(FactoryActivity.Action.class)
    void humanSuspendsReviewBeforeAnyFix(FactoryActivity.Action action) throws Exception {
        activity.replay(activity.delivery(action,FactoryActivity.Sender.HUMAN,1));
        activity.receipts(1,"suspended");
        assertSuspendedReview();
    }

    private void assertSuspendedReview() throws Exception {
        observer.advance(id);
        var item=store.load(id);
        assertEquals("suspended",item.workflowStatus());
        assertEquals("human_takeover",item.reason());
        assertEquals("900123",item.control().operator());
        assertFalse(item.progress().reserved());
        assertEquals(1,store.history(id).stream()
                .filter(e->"HUMAN_TAKEOVER".equals(((WorkItemEvent)e.payload()).milestone())).count());
        assertEquals(0,count("SELECT count(*) FROM work_review_fix WHERE work_item_id=?",id));
    }

    enum Outcome { HUMAN_TAKEOVER, REVIEW_FIX }

    @ParameterizedTest @EnumSource(Outcome.class)
    void scanningReviewAndTwoInlineCommentsLeaveTheNextDecisionToTheHumanOrReviewLoop(Outcome outcome) throws Exception {
        var before=store.load(id);
        int size=store.history(id).size();
        var sequence=List.of(activity.delivery(FactoryActivity.Action.REVIEW,FactoryActivity.Sender.BOT,1),
                activity.delivery(FactoryActivity.Action.INLINE,FactoryActivity.Sender.BOT,2),
                activity.delivery(FactoryActivity.Action.INLINE,FactoryActivity.Sender.BOT,3));
        for(String payload:sequence)activity.replay(payload);
        activity.receipts(3,"ignored_bot");
        assertEquals(size,store.history(id).size());
        assertEquals("active",store.load(id).workflowStatus());
        assertEquals(before.progress(),store.load(id).progress());
        if(outcome==Outcome.HUMAN_TAKEOVER) {
            activity.replay(activity.delivery(FactoryActivity.Action.CONVERSATION,FactoryActivity.Sender.HUMAN,4));
            for(String payload:sequence)consumer.on(payload);
            assertSuspendedReview();
        } else {
            assertOriginalFix();
        }
    }
}
