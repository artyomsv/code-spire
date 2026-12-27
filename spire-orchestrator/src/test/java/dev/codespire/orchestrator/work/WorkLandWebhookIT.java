package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.IntegrationEvent;
import dev.codespire.contract.work.*;
import dev.codespire.orchestrator.work.FactoryActivity.Webhook;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import java.sql.*;
import java.time.Instant;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * A person merges or closes the pull request on GitHub (M4 land, spec §7.8, A2, A10). The webhook arrives as the
 * activity GitHubIngress makes of it; routing, the aggregate, the effect row and the sweep are production.
 */
@QuarkusTest
@TestSecurity(user="TEST-land-admin",roles="spire-admin")
class WorkLandWebhookIT extends WorkLandFixture {
    static final String PERSON="900123";
    @Inject WorkGateChannels channels;
    @Inject WorkActivityConsumer consumer;

    @Test void botMergeStillRecordsTheConfirmedMerger() throws Exception {
        String id=atLandGate();mergedBy(PERSON);branchAt(HEAD,204);
        var activity=new FactoryActivity(this,consumer,id);
        activity.replay(activity.webhook(Webhook.MERGE,FactoryActivity.Sender.BOT,1));
        landed(id);
        assertEquals(PERSON,store.load(id).progress().execution().landing().mergedBy());
        assertEquals(1,landings(id));
        assertFalse(takenOver(id));
    }

    @Test void botCloseStillStopsTheItem() throws Exception {
        String id=atLandGate();branchAt(HEAD,204);
        var activity=new FactoryActivity(this,consumer,id);
        activity.replay(activity.webhook(Webhook.CLOSE,FactoryActivity.Sender.BOT,1));
        assertEquals("stopped",store.load(id).workflowStatus());
        assertEquals("PULL_REQUEST_CLOSED",store.load(id).milestone());
        assertFalse(takenOver(id));
    }

    @Test void pendingWebhookGuardsReadmissionBeforeTheFirstRead() throws Exception {
        String id = atLandGate();
        control.stopLand(new WorkItemControl.LandRequest(id, store.history(id).size(), "TEST-admin", "TEST-stop"));
        var attempted = new java.util.concurrent.atomic.AtomicBoolean();
        io.quarkus.test.junit.QuarkusMock.installMockForType(new WorkLandReads() {
            @Override dev.codespire.contract.port.PullRequestLander.LandState readPullRequest(WorkItemEvent item, long number) {
                attempted.set(true);
                // The stand-in has an empty store field of its own.
                long revision = WorkLandWebhookIT.this.store.history(id).size();
                assertEquals("readmission_merge_unconfirmed", transitions.resume(id, revision, true).reason());
                return null;
            }
        }, WorkLandReads.class);
        channels.activity(repository, closedOnGitHub(id,"merged",PERSON,PERSON), "TEST-reading");
        assertTrue(attempted.get());
        assertEquals(1, count("SELECT count(*) FROM work_land_observation WHERE work_item_id=?", id));
    }

    @Test void automaticStopStillRecordsCloseAndSubsequentHandMerge() throws Exception {
        String id = atLandGate();
        var item = store.load(id);
        append(id, WorkItemLifecycle.state(item, "stopped", "run_failed", "WORK_ITEM_REFUSED", null, item.progress().reserve(false)));
        channels.activity(repository, closedOnGitHub(id,"closed",PERSON,null), "TEST-auto-close");
        assertEquals("pr_closed_by_human", store.load(id).reason());
        mergedBy(PERSON);
        channels.activity(repository, closedOnGitHub(id,"merged",PERSON,PERSON), "TEST-auto-merge");
        landed(id);
        assertEquals(1, postLandComments(id));
    }

    /** What GitHubIngress makes of a pull request closed on GitHub: the sender stays the actor, merged_by is the merger. */
    IntegrationEvent.RepositoryActivity closedOnGitHub(String id,String kind,String sender,String mergedBy) {
        WorkItemEvent item=store.load(id);
        return new IntegrationEvent.RepositoryActivity(sources.get(source).orElseThrow().repository(),kind,sender,"refs/heads/"+item.control().branch(),
                HEAD,item.progress().execution().pullRequest().number(),null,null,false).withMergedBy(mergedBy);
    }
    String receipt(String id,String delivery) throws SQLException {
        try(Connection c=dataSource.getConnection();PreparedStatement ps=c.prepareStatement(
                "SELECT outcome FROM work_activity_receipt WHERE work_item_id=? AND channel='scm' AND delivery_id=?")) {
            ps.setString(1,id);ps.setString(2,delivery);
            try(ResultSet rs=ps.executeQuery()){return rs.next()?rs.getString(1):null;}
        }
    }
    long postLandComments(String id) throws SQLException {
        return count("SELECT count(*) FROM work_tracker_outbox WHERE work_item_id=? AND effect_class='post_land'",id);
    }
    boolean takenOver(String id) {
        return store.history(id).stream().anyMatch(event->"HUMAN_TAKEOVER".equals(((WorkItemEvent)event.payload()).milestone()));
    }

    @Test void activityAndMergeRedeliveryPreserveTheLocalStop() throws Exception {
        String id = approved();
        openAt(HEAD,"clean",null);
        merge(aResponse().withStatus(502));
        land.drain();
        assertEquals(200, control.stopLand(new WorkItemControl.LandRequest(id, store.history(id).size(), "TEST-admin", "TEST-stop")).status());
        channels.activity(repository,closedOnGitHub(id,"push",PERSON,null),"TEST-push-after-stop");
        channels.activity(repository,closedOnGitHub(id,"closed",PERSON,null),"TEST-close-after-stop");
        mergedBy(PERSON);
        for (int i=0; i<2; i++)
            channels.activity(repository,closedOnGitHub(id,"merged",PERSON,PERSON),"TEST-merge-after-stop");
        land.drain();
        assertFalse(takenOver(id));
        assertEquals("stopped", store.load(id).workflowStatus());
        assertEquals("land_stopped_by_operator", store.load(id).reason());
        assertEquals(PERSON, store.load(id).progress().execution().landing().mergedBy());
        assertEquals(1, landings(id));
        assertEquals(1, merges());
        assertEquals(0, deletes());
        assertEquals(0, postLandComments(id));
    }

    @Test void aHandMergeCompletesWithTheHumanAsMerger() throws Exception {
        String id=atLandGate();mergedBy(PERSON);branchAt(HEAD,204);
        channels.activity(repository,closedOnGitHub(id,"merged",PERSON,PERSON),"TEST-hand-merge");
        landed(id);assertFalse(takenOver(id));
        WorkLanding landing=store.load(id).progress().execution().landing();
        assertEquals(PERSON,landing.mergedBy());assertEquals(MERGED,landing.mergeCommit());
        // GitHub's pull request read does not say which method a person used; the saved setting is not a fact about it.
        assertEquals("unknown",landing.method());
        assertEquals(1,postLandComments(id));
        // The branch is the factory's, so it is still deleted, by the sweep and at the merged head.
        assertEquals("cleaning",effect(id,"state"));assertEquals(PERSON,effect(id,"merged_by"));
        land.drain();
        assertEquals(1,deletes());assertEquals(0,merges());assertEquals("done",effect(id,"state"));
    }
    /**
     * Reading a merge needs no merge rights: with the FACTORY account gone the reviewer reads the pull request, so a
     * hand merge is still recorded and the ticket is still told (code-quality review of the branch).
     */
    @Test void aHandMergeIsReadThroughTheReviewerWhenTheFactoryIsUnavailable() throws Exception {
        String id=atLandGate();mergedBy(PERSON);branchAt(HEAD,204);
        executeWith("DELETE FROM repository_account WHERE repository_id=? AND role='FACTORY'",repository);
        channels.activity(repository,closedOnGitHub(id,"merged",PERSON,PERSON),"TEST-hand-merge-reviewer-read");
        landed(id);
        assertEquals(PERSON,store.load(id).progress().execution().landing().mergedBy());
        assertEquals(1,postLandComments(id));
        assertEquals(0,merges());
    }
    @Test void aHandMergeOfAnApprovedLandMovesItsEffectToCleaning() throws Exception {
        String id=approved();assertEquals("pending",effect(id,"state"));
        mergedBy(PERSON);branchAt(HEAD,204);
        channels.activity(repository,closedOnGitHub(id,"merged",PERSON,PERSON),"TEST-hand-merge-approved");
        landed(id);assertEquals("cleaning",effect(id,"state"));assertEquals(MERGED,effect(id,"merge_commit"));
        land.drain();
        assertEquals(0,merges());assertEquals(1,deletes());assertEquals(1,landings(id));
    }
    @Test void theFactorysOwnMergeWebhookIsLeftToTheEffect() throws Exception {
        factoryIdentity(FACTORY_ID);
        String id=approved();openAt(HEAD,"clean",null);merge(aResponse().withStatus(502));branchAt(HEAD,204);
        land.drain();assertEquals("uncertain",effect(id,"state"));
        // GitHub finished the factory's merge, and its webhook arrives before the effect read the merge back.
        mergedBy(FACTORY_ID);
        channels.activity(repository,closedOnGitHub(id,"merged",FACTORY_ID,FACTORY_ID),"TEST-factory-merge-hook");
        assertEquals("recorded_machine",receipt(id,"TEST-factory-merge-hook"));
        assertEquals("active",store.load(id).workflowStatus());assertEquals(0,landings(id));
        land.drain();
        assertEquals(1,landings(id));landed(id);
        assertEquals(WorkLanding.FACTORY,store.load(id).progress().execution().landing().mergedBy());
    }
    @Test void aMergeWebhookFromTheRecordedFactoryAfterRotationIsLeftToTheEffect() throws Exception {
        factoryIdentity(FACTORY_ID);String id=approved();
        assertEquals(FACTORY_ID,store.load(id).control().factoryActor());
        factoryIdentity("900322");mergedBy(FACTORY_ID);
        channels.activity(repository,closedOnGitHub(id,"merged",FACTORY_ID,FACTORY_ID),"TEST-recorded-factory-hook");
        assertEquals("recorded_machine",receipt(id,"TEST-recorded-factory-hook"));
        assertEquals("active",store.load(id).workflowStatus());assertEquals(0,landings(id));
    }
    @Test void aMergeWebhookFromTheCurrentFactoryIsLeftToTheEffect() throws Exception {
        String id=approved();factoryIdentity(FACTORY_ID);
        assertNotEquals(FACTORY_ID,store.load(id).control().factoryActor(),"the claim recorded the identity before the rotation");
        mergedBy(FACTORY_ID);
        channels.activity(repository,closedOnGitHub(id,"merged",FACTORY_ID,FACTORY_ID),"TEST-current-factory-hook");
        assertEquals("recorded_machine",receipt(id,"TEST-current-factory-hook"));
        assertEquals("active",store.load(id).workflowStatus());assertEquals(0,landings(id));
    }
    // The webhook loop skips a completed item, so the second observer is called directly.
    @Test void aSecondLandingForTheSamePullRequestIsANoOp() throws Exception {
        String id=approved();openAt(HEAD,"clean",null);merge(merged());branchAt(HEAD,204);
        land.drain();landed(id);
        mergedBy(PERSON);
        WorkItemTransitions.Outcome again=landTransitions.landedByHuman(id,new WorkLandTransitions.HandMerge("TEST-late-hook",store.load(id).progress().execution().pullRequest().number(),PERSON));
        assertEquals(200,again.status());assertEquals("landing_already_recorded",again.reason());
        assertEquals(1,landings(id));assertEquals(WorkLanding.FACTORY,store.load(id).progress().execution().landing().mergedBy());
    }
    @Test void aHandMergeWhileInReviewCompletes() throws Exception {
        String id=delivered(61);
        assertEquals("review",store.load(id).phase());assertEquals("active",store.load(id).workflowStatus());
        mergedBy(PERSON);branchAt(HEAD,204);
        channels.activity(repository,closedOnGitHub(id,"merged",PERSON,PERSON),"TEST-merge-in-review");
        landed(id);assertFalse(takenOver(id));
        assertEquals(PERSON,store.load(id).progress().execution().landing().mergedBy());
    }
    @Test void aHandMergeOfASuspendedItemCompletes() throws Exception {
        String id=atLandGate();control.suspend(id,"scm","TEST-human-push","900555",HEAD);
        assertEquals("suspended",store.load(id).workflowStatus());
        mergedBy(PERSON);branchAt(HEAD,204);
        channels.activity(repository,closedOnGitHub(id,"merged",PERSON,PERSON),"TEST-merge-after-takeover");
        landed(id);assertEquals(PERSON,store.load(id).progress().execution().landing().mergedBy());
    }
    // A merge whose read-back fails is kept and read again by the sweep, never dead-lettered with its webhook.
    @Test void aHandMergeWhoseReadFailsIsReadAgainUntilConfirmed() throws Exception {
        String id=atLandGate();Instant start=Instant.now();clockAt(start);branchAt(HEAD,204);
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(aResponse().withStatus(502)));
        channels.activity(repository,closedOnGitHub(id,"merged",PERSON,PERSON),"TEST-hand-merge-unread");
        assertNotNull(receipt(id,"TEST-hand-merge-unread"));assertEquals("waiting_approval",store.load(id).workflowStatus());
        land.drain();
        assertEquals("waiting_approval",store.load(id).workflowStatus());
        int reads=pullReads();land.drain();
        assertEquals(reads,pullReads(),"a backed-off observation is not read again before its next check");
        now.set(start.plusSeconds(61));mergedBy(PERSON);
        land.drain();
        landed(id);assertEquals(1,landings(id));assertEquals(PERSON,store.load(id).progress().execution().landing().mergedBy());
        land.drain();
        assertEquals(1,deletes());assertEquals(0,merges());assertEquals("done",effect(id,"state"));
    }
    // The webhook says merged before the pull request read does; only the read records, so it is asked again.
    @Test void aHandMergeTheReadDoesNotYetShowIsReadAgain() throws Exception {
        String id=atLandGate();branchAt(HEAD,204);openAt(HEAD,"clean",null);
        channels.activity(repository,closedOnGitHub(id,"merged",PERSON,PERSON),"TEST-hand-merge-unconfirmed");
        assertEquals("waiting_approval",store.load(id).workflowStatus());
        mergedBy(PERSON);
        land.drain();
        landed(id);assertEquals(1,landings(id));
    }
    @Test void anUnreadHandMergeOfARetiredItemIsNotReadAgain() throws Exception {
        String id=atLandGate();Instant start=Instant.now();clockAt(start);
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(aResponse().withStatus(502)));
        channels.activity(repository,closedOnGitHub(id,"merged",PERSON,PERSON),"TEST-hand-merge-retired");
        control.retire(id,"TEST-retire","TEST retired");assertEquals("retired",store.load(id).workflowStatus());
        int reads=pullReads();now.set(start.plusSeconds(61));
        land.drain();now.set(start.plusSeconds(122));land.drain();
        assertEquals(reads,pullReads());assertEquals(0,landings(id));
    }
    @Test void aCloseStopsTheItemWithoutDeletingTheBranch() throws Exception {
        String id=atLandGate();branchAt(HEAD,204);
        channels.activity(repository,closedOnGitHub(id,"closed",PERSON,null),"TEST-hand-close");
        WorkItemEvent item=store.load(id);
        assertEquals("stopped",item.workflowStatus());assertEquals("pr_closed_by_human",item.reason());assertEquals("PULL_REQUEST_CLOSED",item.milestone());
        assertFalse(takenOver(id));
        land.drain();
        assertEquals(0,deletes());assertEquals(0,landings(id));assertEquals(0,postLandComments(id));
    }
    @Test void aCloseOfAnApprovedLandEndsItsEffect() throws Exception {
        String id=approved();assertEquals("pending",effect(id,"state"));
        openAt(HEAD,"clean",null);merge(merged());branchAt(HEAD,204);
        channels.activity(repository,closedOnGitHub(id,"closed",PERSON,null),"TEST-hand-close-approved");
        assertEquals("stopped",store.load(id).workflowStatus());assertEquals("closed",effect(id,"state"));
        land.drain();
        assertEquals(0,merges());assertEquals(0,deletes());
    }
}
