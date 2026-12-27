package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.*;
import dev.codespire.contract.work.*;
import dev.codespire.orchestrator.work.FactoryActivity.Webhook;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
class WorkGateTakeoverIT extends WorkGateFixture {
    @jakarta.inject.Inject WorkResumePreview previews;

    private WorkItemControl.ResumeRequest request(long revision, String binding) {
        return new WorkItemControl.ResumeRequest(ResumeOptions.Choice.CONTINUE, revision, binding, "TEST-reviewed current head");
    }

    private FactoryActivity activityAtLandGate() throws Exception {
        landGate();
        return new FactoryActivity(this,consumer,itemId);
    }

    @Test void externalBotPushInvalidatesAnInFlightResumeWithoutReplacingTheCause() throws Exception {
        FactoryActivity activity=activityAtLandGate();
        activity.replay(activity.delivery(FactoryActivity.Action.CONVERSATION,FactoryActivity.Sender.HUMAN,1));
        WorkItemEvent first=store.load(itemId);
        long revision=store.history(itemId).size();
        var observed=previews.observe(itemId);
        activity.replay(activity.webhook(Webhook.push("c".repeat(40)),FactoryActivity.Sender.BOT,2));
        activity.receipts(1,"ignored_bot");
        assertEquals(revision+1,store.history(itemId).size());
        WorkItemTransitions.Outcome stale=transitions.resumeControlled(itemId, new WorkResumeDecision("TEST-operator",
                request(revision, observed.preview().binding()), observed));
        assertEquals(409,stale.status());
        assertEquals("work_item_changed",stale.reason());
        WorkItemEvent suspended=store.load(itemId);
        assertEquals("BRANCH_UPDATED",suspended.milestone());
        assertEquals(first.control(),suspended.control());
        assertEquals("suspended",suspended.workflowStatus());
        assertEquals("human_takeover",suspended.reason());
    }

    @Test void eachHumanBranchUpdateInvalidatesAnInFlightResumeWithoutReplacingTheCause() throws Exception {
        var activity=activityAtLandGate();
        activity.replay(activity.delivery(FactoryActivity.Action.CONVERSATION,FactoryActivity.Sender.HUMAN,1));
        var first=store.load(itemId);
        long revision=store.history(itemId).size();
        var observed=previews.observe(itemId);

        var push=new IntegrationEvent.RepositoryActivity(event("push","900456").repo(),"push","900456",
                "refs/heads/"+BRANCH,OLD_HEAD,0,null,null,false);
        channels.activity(repository,push,"TEST-later-push");
        channels.activity(repository,push,"TEST-later-push");
        assertEquals(revision+1,store.history(itemId).size());
        var stale=transitions.resumeControlled(itemId, new WorkResumeDecision("TEST-operator",
                request(revision, observed.preview().binding()), observed));
        assertEquals(409,stale.status());
        assertEquals("work_item_changed",stale.reason());
        activity.replay(activity.delivery(FactoryActivity.Action.SYNCHRONIZE,FactoryActivity.Sender.HUMAN,3));
        assertEquals(revision+2,store.history(itemId).size());
        assertEquals(first.control(),store.load(itemId).control());
        assertEquals("suspended",store.load(itemId).workflowStatus());
        assertEquals("human_takeover",store.load(itemId).reason());
    }

    @Test void classifiedActivityStillRequiresLinkageAndRecognizesMachineIdsFirst() throws Exception {
        landGate();
        var unlinked=new IntegrationEvent.RepositoryActivity(event("push","900456").repo(),"push","900456",
                "refs/heads/TEST-other",HEAD,42,null,null,false)
                .withAttribution(new ActivityAttribution(true,"TEST-scanner[bot]","edited the pull request"));
        channels.activity(repository,unlinked,"TEST-other-branch");
        assertEquals(0,count("SELECT count(*) FROM work_activity_receipt WHERE work_item_id=? AND channel='scm'",itemId));

        execute("UPDATE scm_provider SET bot_account_id='900777' WHERE id=?",account);
        var activity=new FactoryActivity(this,consumer,itemId);
        activity.replay(activity.delivery(FactoryActivity.Action.PUSH,FactoryActivity.Sender.BOT.withId(900001),1));
        activity.replay(activity.delivery(FactoryActivity.Action.PUSH,FactoryActivity.Sender.BOT.withId(900777),2));
        activity.receipts(2,"recorded_machine");
        activity.receipts(0,"ignored_bot");
        assertEquals("OPEN",store.load(itemId).gate().state());
    }

    @Test void scanningSequencePreservesOpenGateUntilHumanComment() throws Exception {
        var activity=activityAtLandGate();
        int size=store.history(itemId).size();
        activity.replay(activity.delivery(FactoryActivity.Action.REVIEW,FactoryActivity.Sender.BOT,1));
        activity.replay(activity.delivery(FactoryActivity.Action.INLINE,FactoryActivity.Sender.BOT,2));
        activity.replay(activity.delivery(FactoryActivity.Action.INLINE,FactoryActivity.Sender.BOT,3));
        activity.receipts(3,"ignored_bot");
        assertEquals(size,store.history(itemId).size());
        assertEquals("OPEN",store.load(itemId).gate().state());
        activity.replay(activity.delivery(FactoryActivity.Action.CONVERSATION,FactoryActivity.Sender.HUMAN,4));
        assertEquals(size+1,store.history(itemId).size());
        assertEquals("HUMAN_TAKEOVER",store.load(itemId).milestone());
        assertEquals("SUPERSEDED",store.load(itemId).gate().state());
    }

    @ParameterizedTest @EnumSource(FactoryActivity.Action.class)
    @TestSecurity(user="TEST-takeover-viewer",roles="spire-viewer")
    void linkedBotPreservesGateAndHumanStillTakesOver(FactoryActivity.Action action) throws Exception {
        var activity=activityAtLandGate();
        var before=store.load(itemId);
        int size=store.history(itemId).size();
        String bot=activity.delivery(action,FactoryActivity.Sender.BOT,1);
        activity.replay(bot);
        activity.receipts(1,"ignored_bot");
        assertEquals(size,store.history(itemId).size());
        assertEquals(before.gate(),store.load(itemId).gate());
        assertEquals("waiting_approval",store.load(itemId).workflowStatus());

        activity.replay(activity.delivery(action,FactoryActivity.Sender.HUMAN,2));
        consumer.on(bot);
        activity.receipts(1,"suspended");
        assertEquals(size+1,store.history(itemId).size());
        var item=store.load(itemId);
        assertEquals("HUMAN_TAKEOVER",item.milestone());
        assertEquals("human_takeover",item.reason());
        assertEquals("suspended",item.workflowStatus());
        assertEquals("SUPERSEDED",item.gate().state());
        assertEquals("900123",item.control().operator());
        assertFalse(item.progress().reserved());
        assertTakeoverDetail(item,description(action));
    }

    private static String description(FactoryActivity.Action action) {
        return switch(action) {
            case REVIEW -> "submitted a review";
            case INLINE -> "left an inline comment";
            case CONVERSATION -> "commented on the pull request";
            case PUSH -> "pushed to the branch";
            case SYNCHRONIZE -> "updated the pull request branch";
            case EDITED -> "edited the pull request";
        };
    }

    private void assertTakeoverDetail(WorkItemEvent item,String description) throws Exception {
        assertEquals(new WorkControl.Takeover("TEST-person",description),item.control().takeover());
        assertTrue(item.control().note().contains("publication already in progress may complete"));
        var detail=resource.get(itemId);
        assertEquals(item.control(),detail.control());
        assertFalse(mapper.writeValueAsString(detail).contains(FactoryActivity.EXTERNAL));
    }

    @Test void fixUsesStableActorPermissionBeforeBotExemption() throws Exception {
        var activity=activityAtLandGate();
        assertTrue(permissions.authorize(repository,"900123").allowed());
        activity.replay(activity.webhook(Webhook.FIX,FactoryActivity.Sender.BOT.withId(900123),1));
        activity.receipts(1,"authorized_fix");
        assertFalse(permissions.authorize(repository,"900456").allowed());
        activity.replay(activity.webhook(Webhook.FIX,FactoryActivity.Sender.BOT,2));
        activity.receipts(1,"ignored_bot");
        assertEquals("OPEN",store.load(itemId).gate().state());
        readOnly("900456");
        activity.replay(activity.webhook(Webhook.FIX,FactoryActivity.Sender.HUMAN.withId(900456),3));
        activity.receipts(1,"suspended");
        assertEquals("900456",store.load(itemId).control().operator());
    }

    /** GitHub says that this person can read the repository and not push to it. */
    private void readOnly(String actor) {
        forge.stubFor(get(urlEqualTo("/user/"+actor)).willReturn(okJson("{\"id\":"+actor+",\"login\":\"TEST-reader\"}")));
        forge.stubFor(get(urlEqualTo("/repos/"+scope+"/collaborators/TEST-reader/permission"))
                .willReturn(okJson("{\"permission\":\"read\",\"user\":{\"id\":"+actor+"}}")));
    }

    /** The forge does not answer for this person here, so nobody knows whether they are allowed. */
    @Test void aCommandWhosePermissionCannotBeReadIsNotATakeover() throws Exception {
        var activity=activityAtLandGate();
        int size=store.history(itemId).size();
        activity.replay(activity.webhook(Webhook.FIX,FactoryActivity.Sender.HUMAN.withId(900456),1));
        activity.receipts(1,"command_permission_unknown");
        assertEquals(size,store.history(itemId).size());
        assertEquals("OPEN",store.load(itemId).gate().state());
    }

    @Test void anApproveCommentOnThePullRequestAnswersNothingAndIsNotATakeover() throws Exception {
        var activity=activityAtLandGate();
        int size=store.history(itemId).size();
        activity.replay(activity.webhook(comment("/approve"),FactoryActivity.Sender.HUMAN,1));
        activity.receipts(1,"command_refused:command_on_pull_request");
        assertEquals(1,replies());
        activity.replay(activity.webhook(comment("/review"),FactoryActivity.Sender.HUMAN,2));
        activity.receipts(1,"authorized_command");
        activity.replay(activity.webhook(comment("/approve"),FactoryActivity.Sender.BOT.withId(900123),3));
        activity.receipts(1,"ignored_bot");
        assertEquals(1,replies(),"only a person's answer gets a reply");
        assertEquals(size,store.history(itemId).size());
        assertEquals("OPEN",store.load(itemId).gate().state());
    }

    @Test void anApproveCommentByAPersonWithoutPushAccessIsStillAComment() throws Exception {
        var activity=activityAtLandGate();
        readOnly("900456");
        activity.replay(activity.webhook(comment("/approve"),FactoryActivity.Sender.HUMAN.withId(900456),1));
        activity.receipts(1,"suspended");
        assertEquals(0,replies());
    }

    /** One reply in a finding's thread reaches the factory twice: as an inline comment and as a review without a body. */
    @Test void aFixInAFindingsThreadIsNotATakeover() throws Exception {
        var activity=activityAtLandGate();
        int size=store.history(itemId).size();
        activity.replay(activity.webhook(new Webhook("pull_request_review_comment","created","/fix"),FactoryActivity.Sender.HUMAN,1));
        activity.nothingToDeliver(new Webhook("pull_request_review","submitted",""),FactoryActivity.Sender.HUMAN,2);
        activity.receipts(1,"authorized_fix");
        activity.replay(activity.webhook(new Webhook("pull_request_review","submitted","/review"),FactoryActivity.Sender.HUMAN,3));
        activity.receipts(1,"authorized_command");
        assertEquals(size,store.history(itemId).size());
        assertEquals("OPEN",store.load(itemId).gate().state());
    }

    /** The /fix list says who may start a paid fix. It takes away no other right, and it gives none. */
    @Test void theFixListDecidesNoOtherCommand() throws Exception {
        var activity=activityAtLandGate();
        String override="INSERT INTO repository_fix_actor(repository_id,actor_id,effect) VALUES (?,?,?)";
        executeWith(override,repository,"900123","DENY");
        activity.replay(activity.webhook(comment("/review"),FactoryActivity.Sender.HUMAN,1));
        activity.receipts(1,"authorized_command");
        assertEquals("OPEN",store.load(itemId).gate().state());
        executeWith(override,repository,"900456","ALLOW");
        readOnly("900456");
        activity.replay(activity.webhook(comment("/approve"),FactoryActivity.Sender.HUMAN.withId(900456),2));
        activity.receipts(1,"suspended");
        assertEquals(0,replies());
    }

    private static Webhook comment(String text) {return new Webhook("issue_comment","created",text);}

    @Test void classifiedReviewsStillRequireLiveHumanApprovalOnTheBoundHead() throws Exception {
        var activity=activityAtLandGate();
        String reviewPath="/repos/"+scope+"/pulls/42/reviews/17";
        forge.stubFor(get(urlEqualTo(reviewPath)).willReturn(okJson(
                "{\"id\":17,\"state\":\"APPROVED\",\"commit_id\":\""+HEAD+"\",\"user\":{\"id\":900123,\"type\":\"Bot\"}}")));
        activity.replay(activity.webhook(Webhook.APPROVAL,FactoryActivity.Sender.BOT.withId(900123),1));
        forge.verify(getRequestedFor(urlEqualTo(reviewPath)));
        assertEquals(0,resolved());
        activity.receipts(0,"ignored_bot");
        approval("APPROVED",OLD_HEAD);
        activity.replay(activity.webhook(Webhook.APPROVAL,FactoryActivity.Sender.HUMAN,2));
        assertEquals(0,resolved());
        approval("APPROVED",HEAD);
        activity.replay(activity.webhook(Webhook.APPROVAL,FactoryActivity.Sender.HUMAN,3));
        assertEquals(1,resolved());
    }

    @TestSecurity(user="TEST-takeover-viewer",roles="spire-viewer")
    @Test void refusedResumeRefetchesHeadAndPreservesTakeover()throws Exception {
        var activity=activityAtLandGate();
        String push=activity.delivery(FactoryActivity.Action.PUSH,FactoryActivity.Sender.HUMAN,1);
        activity.replay(push);
        var first=resource.get(itemId);
        assertEquals(HEAD,first.control().observedHead());
        assertEquals(new WorkControl.Takeover("TEST-person","pushed to the branch"),first.control().takeover());
        String later=activity.webhook(Webhook.PRIVATE_COMMENT,FactoryActivity.Sender.HUMAN.withId(900456),2);
        activity.replay(later);
        activity.replay(activity.delivery(FactoryActivity.Action.REVIEW,FactoryActivity.Sender.BOT,3));
        activity.receipts(1,"already_suspended");
        activity.receipts(1,"ignored_bot");
        var reloaded=resource.get(itemId);
        assertEquals(first.revision(),reloaded.revision());
        assertEquals(first.control(),reloaded.control());
        assertEquals(first.control(),store.load(itemId).control());
        forge.stubFor(get(urlEqualTo("/repos/"+scope+"/branches/"+BRANCH)).willReturn(okJson("{\"name\":\""+BRANCH+"\",\"commit\":{\"sha\":\""+HEAD+"\"}}")));
        long version=store.history(itemId).size();
        assertEquals(409,control.resume(itemId,"TEST-operator",request(version+1,"TEST-binding")).status());
        assertEquals("suspended",store.load(itemId).workflowStatus());
        // This synthetic gate has no approved preparation to establish ownership.
        var preview=previews.preview(itemId);
        assertTrue(preview.choices().getFirst().refusals().contains("land_ownership_unconfirmed"));
        assertEquals(409,control.resume(itemId,"TEST-operator",request(version,preview.binding())).status());
        consumer.on(push);
        consumer.on(later);
        assertEquals(first.control(),resource.get(itemId).control());
        assertEquals(version,store.history(itemId).size());
        assertEquals("suspended",store.load(itemId).workflowStatus());
        forge.verify(getRequestedFor(urlEqualTo("/repos/"+scope+"/branches/"+BRANCH)));
    }
    @Test void retiredItemNeverResumes()throws Exception {
        var activity=activityAtLandGate();
        activity.replay(activity.delivery(FactoryActivity.Action.REVIEW,FactoryActivity.Sender.HUMAN,1));
        control.retire(itemId,"TEST-retired","TEST-confirmed deleted");
        assertEquals("retired",store.load(itemId).workflowStatus());
        assertNull(store.load(itemId).control().takeover());
        assertEquals(409,control.resume(itemId,"TEST-operator",request(store.history(itemId).size(),"TEST-binding")).status());
        assertEquals(409,transitions.resume(itemId,store.history(itemId).size(),true).status());
        assertEquals("retired",store.load(itemId).workflowStatus());
    }
}
