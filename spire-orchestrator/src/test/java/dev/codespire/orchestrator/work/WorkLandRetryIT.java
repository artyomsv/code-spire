package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.work.*;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.response.ValidatableResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import java.util.*;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Retry land and Stop on an item land handed to the operator (M4 land, spec §7.6, A3). Retry opens a fresh land gate
 * on the head that was verified and reviewed, never on the pull request's current head and never by reusing an
 * earlier approval; Stop ends the item and leaves the pull request alone. The endpoints, the control, the decider, the
 * sweep and the GitHub lander are production; GitHub is the fixture's WireMock.
 */
@QuarkusTest
@TestSecurity(user="TEST-land-admin",roles="spire-admin")
class WorkLandRetryIT extends WorkContinuedLandFixture {
    static final String FIXED="f".repeat(40);

    /** An approved land GitHub refuses for something only a person can give. */
    String handedBlocked() throws Exception {
        String id=approved();openAt(HEAD,"blocked",null);land.drain();
        handed(id,"land_blocked");return id;
    }
    ValidatableResponse command(String id,String action,long revision,String note) {
        return given().contentType("application/json").body(Map.of("expectedRevision",revision,"note",note))
                .post("/api/work-items/"+id+"/"+action).then();
    }
    ValidatableResponse retry(String id,String note) {return command(id,"retry-land",store.history(id).size(),note);}
    ValidatableResponse stop(String id,String note) {return command(id,"stop-land",store.history(id).size(),note);}
    long effects(String id,String state) throws Exception {
        return count("SELECT count(*) FROM work_land_effect WHERE work_item_id=? AND state=?",id,state);
    }
    WorkGate lastApproved(String id) {
        return store.history(id).stream().map(event->((WorkItemEvent)event.payload()).gate())
                .filter(gate->gate!=null && "land".equals(gate.phase()) && "APPROVED".equals(gate.state())).reduce((first,second)->second).orElseThrow();
    }

    enum Restriction { OFF, NO_PROFILE, AUTOMATIC }

    private void restricted(String id, String reason) throws Exception {
        WorkItemEvent before = store.load(id);
        WorkGate gate = before.gate();
        int size = store.history(id).size();
        var result = transitions.answer(gate.id(), gate.version(), "TEST-stale", true, null, "TEST-admin");
        assertEquals(409, result.status());
        assertEquals(reason, result.reason());
        var facts = WorkItemTransitions.facts(store.history(id));
        assertEquals("GATE_SUPERSEDED", facts.get(size).milestone());
        assertEquals(reason, facts.get(size).reason());
        assertEquals("SUPERSEDED", transitions.gateFromHistory(id, gate.id()).state());
        WorkItemEvent wait = facts.getLast();
        assertEquals("LAND_HANDED", wait.milestone());
        assertEquals("land_policy_changed", wait.reason());
        assertTrue(WorkItemLifecycle.landHandedOver(wait));
        assertNull(wait.gate());
        assertFalse(wait.progress().reserved());
        assertEquals(before.progress().execution(), wait.progress().execution());
        assertEquals(policies.get(repository).revision(), wait.policyRevision());
        assertTrue(resource.get(id).land().handedOver());
        assertTrue(resource.get(id).land().stoppable());
        assertEquals(0, count("SELECT count(*) FROM work_land_effect WHERE work_item_id=?", id));
        assertEquals(0, merges());
    }

    @ParameterizedTest @EnumSource(Restriction.class)
    void restrictedAnswerWaitsForPermissionAndFreshConsent(Restriction restriction) throws Exception {
        String id;
        if (restriction == Restriction.AUTOMATIC) {
            // Admit automatic land, then require a decision only while entering land.
            id = delivered(61, "autonomous");
            saveCeiling("autonomous-land");
            reviewResult(id);
            observer.advance(id);
            saveCeiling("autonomous");
        } else {
            id = atLandGate();
            if (restriction == Restriction.OFF) saveCeiling("suggest");
            else ticketLabels(61);
        }
        WorkGate old = store.load(id).gate();
        openAt(HEAD, "clean", "success");
        restricted(id, restriction == Restriction.NO_PROFILE
                ? "labels_changed_requires_new_decision" : "policy_changed_requires_new_decision");
        WorkPolicy.Selection selection = store.load(id).policy();
        if (restriction == Restriction.NO_PROFILE) assertNull(selection.selected());
        else assertEquals(restriction == Restriction.OFF ? "off" : "auto_if_green", selection.effective().get(WorkPolicy.Phase.LAND));
        int revision = store.history(id).size();
        retry(id, "TEST-still restricted").statusCode(409).body("reason", is("retry_land_unavailable"));
        assertEquals(revision, store.history(id).size());
        switch (restriction) {
            case OFF -> saveCeiling("autonomous");
            case NO_PROFILE -> ticketLabels(61, "TEST-autonomous-land");
            case AUTOMATIC -> saveCeiling("autonomous-land");
        }
        openAt(MOVED, "clean", "success");
        retry(id, "TEST-moved").statusCode(409).body("reason", is("land_head_moved"));
        openAt(HEAD, "clean", "success");
        retry(id, "TEST-restored").statusCode(200);
        command(id, "retry-land", revision, "TEST-repeat").statusCode(409);
        WorkGate fresh = store.load(id).gate();
        assertEquals("LAND_RETRY_REQUESTED", store.load(id).milestone());
        assertNotEquals(old.id(), fresh.id());
        assertEquals(HEAD, fresh.artifact());
        assertEquals("OPEN", fresh.state());
        assertEquals(policies.get(repository).revision(), fresh.policyRevision());
        assertTrue(WorkContinuedLand.isExplicitAnswerRequired(store.history(id)));
        land.drain();
        assertEquals(0, merges());
        assertEquals(1, runCount(id));
    }

    @Test void retryCannotIgnoreChangedPreparationOrAnUnconfirmedMerge() throws Exception {
        String id = handedBlocked();
        int revision = store.history(id).size();
        stubArtifact(71, 57001, "TEST-edited");
        retry(id, "TEST-edited").statusCode(409).body("reason", is("artifacts_changed"));
        stubArtifact(71, 57001, specification);
        executeWith("INSERT INTO work_land_observation(work_item_id,generation,pr_number,delivery_id,reason) VALUES (?,?,901,?,?)",
                id, store.load(id).generation(), "TEST-merge", "merge_not_confirmed");
        retry(id, "TEST-unconfirmed").statusCode(409).body("reason", is("readmission_merge_unconfirmed"));
        assertEquals(revision, store.history(id).size());
    }

    @Test void failedReadKeepsTheDecisionAndStopEndsTheHandOff() throws Exception {
        String id = atLandGate();
        WorkGate gate = store.load(id).gate();
        saveCeiling("suggest");
        openAt(HEAD, "clean", "success");
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/issues/61")).willReturn(serverError()));
        assertEquals(503, transitions.answer(gate.id(), gate.version(), "TEST-read", true, null, "TEST-admin").status());
        assertEquals(gate, store.load(id).gate());
        ticketLabels(61, "TEST-autonomous-land");
        restricted(id, "policy_changed_requires_new_decision");
        stop(id, "TEST-leave open").statusCode(200);
        assertEquals("LAND_STOPPED", store.load(id).milestone());
        assertEquals(0, merges());
    }

    @Test void continuedAutomaticLandStillRequiresAnAnswerAfterPermissionReturns() throws Exception {
        String id = delivered(61, "autonomous");
        reviewResult(id);
        observer.advance(id);
        continueLand(id, HEAD);
        saveCeiling("suggest");
        restricted(id, "policy_changed_requires_new_decision");
        saveCeiling("autonomous");
        retry(id, "TEST-continued").statusCode(200);
        assertEquals("auto_if_green", store.load(id).policy().effective().get(WorkPolicy.Phase.LAND));
        assertEquals("waiting_approval", store.load(id).workflowStatus());
        assertEquals(0, merges());
    }

    @Test void supersedingReviewHoldsTheNewDecision() throws Exception {
        String id = atLandGate();
        var gate = continueLand(id, HEAD).gate();
        reviews.updateStatus(review, "reviewing");
        var answer = transitions.answer(gate.id(), gate.version(), "TEST-review-running", true, null, "TEST-admin");
        assertEquals("land_review_required", answer.reason());
        assertEquals(gate, store.load(id).gate());
        assertEquals(0, effects(id, "pending"));
    }

    @Test void unconfirmedHandMergeBlocksContinuation() throws Exception {
        String id = atLandGate();
        control.suspend(id, "scm", "TEST-takeover", "900123", HEAD);
        tip(id, HEAD);
        var preview = previews.preview(id);
        assertTrue(preview.choices().getFirst().isAvailable());
        executeWith("INSERT INTO work_land_observation(work_item_id,generation,pr_number,delivery_id,reason) VALUES (?,?,901,?,?)",
                id, preview.generation(), "TEST-merge", "merge_not_confirmed");
        var request = new WorkItemControl.ResumeRequest(ResumeOptions.Choice.CONTINUE,
                preview.revision(), preview.binding(), "TEST-note");
        assertEquals("readmission_merge_unconfirmed", control.resume(id, "TEST-admin", request).reason());
        assertEquals("suspended", store.load(id).workflowStatus());
    }

    @Test void continuedGateAtTheRunLimitRejectsOldAnswersAndAnInterveningPush() throws Exception {
        String id = atLandGate("autonomous-one-run");
        WorkGate old = store.load(id).gate();
        var resumed = continueLand(id, HEAD);
        assertEquals(resumed.policy().limits().maxRunsPerItem(), resumed.progress().runs());
        WorkGate fresh = resumed.gate();
        assertNotEquals(old.id(), fresh.id());
        assertEquals("OPEN", fresh.state());
        assertEquals(HEAD, fresh.artifact());
        given().queryParam("item", id).get("/api/approvals").then().statusCode(200)
                .body("size()", is(1)).body("[0].gate.id", is(fresh.id().toString()))
                .body("[0].prReviewAvailable", is(false))
                .body("[0].prReviewDetail", org.hamcrest.Matchers.containsString("after review and checks pass"));
        assertEquals(409, transitions.answer(old.id(), old.version(), "TEST-stale", true, null, "TEST-admin").status());
        var delayed = new ResolveGate(fresh.id(), fresh.version(), "TEST-delayed", true, null, "900123",
                ResolveGate.Channel.PR_REVIEW, fresh.generation(), HEAD);
        assertEquals("explicit_land_answer_required", transitions.answer(delayed).reason());
        stubBranch(resumed.control().branch(), MOVED);
        assertEquals("land_head_moved", transitions.answer(fresh.id(), fresh.version(), "TEST-lag", true, null, "TEST-admin").reason());
        tip(id, MOVED);
        assertEquals("land_head_moved", transitions.answer(fresh.id(), fresh.version(), "TEST-race", true, null, "TEST-admin").reason());
        assertEquals(0, effects(id, "pending"));
        assertEquals(0, merges());
    }

    @Test void retryLandNeedsANoteAndTheRevision() throws Exception {
        String id=handedBlocked();long revision=store.history(id).size();
        retry(id," ").statusCode(400);
        command(id,"retry-land",revision-1,"TEST-retry note").statusCode(409).body("reason",is("work_item_changed"));
        assertEquals(revision,store.history(id).size());assertNull(store.load(id).gate());
    }
    @Test void retryLandOpensAFreshGateThenLandsAfterApproval() throws Exception {
        String id=handedBlocked();WorkGate earlier=lastApproved(id);
        retry(id,"TEST-the code owners approved").statusCode(200);
        WorkItemEvent gated=store.load(id);
        assertEquals("land",gated.phase());assertEquals("waiting_approval",gated.workflowStatus());assertEquals("LAND_RETRY_REQUESTED",gated.milestone());
        assertEquals("OPEN",gated.gate().state());assertEquals(HEAD,gated.gate().artifact());assertNotEquals(earlier.id(),gated.gate().id());
        openAt(HEAD,"clean",null);merge(merged());branchAt(HEAD,204);
        approve(id);land.drain();
        landed(id);assertEquals(1,merges());
        assertEquals(1,effects(id,"handed"));assertEquals(1,effects(id,"done"));
    }
    @Test void retryLandRefusesAMovedPullRequestHead() throws Exception {
        String id=handedBlocked();long revision=store.history(id).size();
        openAt(MOVED,"clean",null);
        retry(id,"TEST-retry note").statusCode(409).body("reason",is("land_head_moved"));
        assertEquals(revision,store.history(id).size(),"no gate opens on a head nobody reviewed");
        assertNull(store.load(id).gate());assertEquals("land_blocked",store.load(id).reason());
    }
    enum Ended { CLOSED, MERGED }
    /** The head is still the verified one, and each case meets one refusal only: a forge can report a merge before it closes. */
    @ParameterizedTest @EnumSource(Ended.class) void aClosedPullRequestOpensNoGate(Ended ended) throws Exception {
        String id=handedBlocked();long revision=store.history(id).size();
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(okJson(pullJson(ended==Ended.MERGED?"open":"closed",ended==Ended.MERGED,HEAD,"unknown",FACTORY_ID))));
        retry(id,"TEST-retry note").statusCode(409).body("reason",is("retry_land_unavailable"));
        assertEquals(revision,store.history(id).size());
        assertNull(store.load(id).gate());assertEquals("land_blocked",store.load(id).reason());
    }
    @Test void anEarlierApprovedGateIsNeverReused() throws Exception {
        String id=handedBlocked();WorkGate earlier=lastApproved(id);
        retry(id,"TEST-retry note").statusCode(200);
        openAt(HEAD,"clean",null);merge(merged());branchAt(HEAD,204);
        WorkItemTransitions.Outcome reused=transitions.answer(earlier.id(),earlier.version(),"TEST-reused-"+UUID.randomUUID(),true,null,"TEST-land-admin");
        assertEquals(409,reused.status());assertEquals("gate_changed",reused.reason());
        land.drain();
        assertEquals(0,merges());assertEquals("waiting_approval",store.load(id).workflowStatus());
    }
    @Test void recheckIsRefusedWhileHanded() throws Exception {
        String id=handedBlocked();long revision=store.history(id).size();
        WorkItemTransitions.Outcome recheck=transitions.resume(id,revision,false);
        assertEquals(409,recheck.status());assertEquals("retry_land_required",recheck.reason());
        given().contentType("application/json").body(new WorkItemResource.Resume(revision,false))
                .post("/api/work-items/"+id+"/resume").then().statusCode(409).body("reason",is("retry_land_required"));
        assertEquals(revision,store.history(id).size());assertNull(store.load(id).gate());
    }
    @Test void retryLandIsAudited() throws Exception {
        String id=handedBlocked();
        retry(id,"TEST-the code owners approved").statusCode(200);
        WorkItemEvent gated=store.load(id);
        assertEquals("TEST-land-admin",gated.control().operator());assertEquals("TEST-the code owners approved",gated.control().note());
        assertEquals(HEAD,gated.control().observedHead());
    }
    @Test void retryOutsideAHandOffIsRefused() throws Exception {
        String id=delivered(61);long revision=store.history(id).size();
        // GitHub holds the verified head, so only the state check refuses.
        openAt(HEAD,"clean",null);
        retry(id,"TEST-retry note").statusCode(409).body("reason",is("retry_land_unavailable"));
        assertEquals(revision,store.history(id).size());
    }
    @Test void theRetryGateBindsTheCurrentPolicyRevision() throws Exception {
        String id=handedBlocked();
        addUnusedMapping();
        long revised = policies.get(repository).revision();
        retry(id,"TEST-retry note").statusCode(200);
        assertEquals(revised,store.load(id).gate().policyRevision());
        openAt(HEAD,"clean",null);merge(merged());branchAt(HEAD,204);
        approve(id);land.drain();
        landed(id);
    }
    @Test void stopLandEndsAHandedItemWithANote() throws Exception {
        String id=handedBlocked();long revision=store.history(id).size();
        stop(id," ").statusCode(400);
        assertEquals(revision,store.history(id).size());
        stop(id,"TEST-merged by hand later").statusCode(200);
        retry(id,"TEST-retry after stop").statusCode(409).body("reason",is("retry_land_unavailable"));
        WorkItemEvent stopped=store.load(id);
        assertEquals("stopped",stopped.workflowStatus());assertEquals("land_stopped_by_operator",stopped.reason());assertEquals("LAND_STOPPED",stopped.milestone());
        assertEquals("TEST-land-admin",stopped.control().operator());assertEquals("TEST-merged by hand later",stopped.control().note());
        assertNotNull(stopped.progress().execution().pullRequest());
        assertEquals(0,merges());assertEquals(0,deletes());
        forge.verify(0,patchRequestedFor(urlPathEqualTo(pulls())));
    }
    private WorkGate lastReviewApproval(String id) {
        return store.history(id).stream().map(event -> ((WorkItemEvent) event.payload()).gate())
                .filter(gate -> gate != null && "review".equals(gate.phase()) && "APPROVED".equals(gate.state()))
                .findFirst().orElseThrow();
    }
    @Test void stopDuringReviewLeavesTheDeliveredPullRequestOpen() throws Exception {
        String id = delivered(61, "autonomous-land-review-approve");
        WorkItemEvent before = store.load(id);
        WorkGate approved = lastReviewApproval(id);
        stop(id, "TEST-stop note").statusCode(200);
        WorkItemEvent stopped = store.load(id);
        assertEquals("stopped", stopped.workflowStatus());
        assertEquals(before.progress().execution(), stopped.progress().execution());
        assertEquals(before.gate(), stopped.gate());
        assertEquals(approved, transitions.gateFromHistory(id, approved.id()));
        forge.verify(0, patchRequestedFor(urlPathEqualTo(pulls())));
    }
    @Test void explicitStopDuringALandFixEndsItsQueuedBuildWithoutHandOff() throws Exception {
        String id = approved();
        openAt(HEAD,"unstable","failure");
        land.drain();
        assertEquals("fixing", effect(id,"state"));
        int before = heldCommands.size();
        stop(id,"TEST-end the fix").statusCode(200);
        dispatcher.drain();
        land.drain();
        assertEquals(before, heldCommands.size());
        assertEquals("land_stopped_by_operator", store.load(id).reason());
        assertEquals("refused", effect(id,"state"));
        assertEquals(0, merges());
        retry(id,"TEST-no handoff").statusCode(409).body("reason",is("retry_land_unavailable"));
    }

    // A fix stopped before delivery (review of slice 7b) goes back to the approved head, so retry decides on that head.
    @Test void retryLandAfterAStoppedFixLandsTheApprovedHead() throws Exception {
        String id=approved();openAt(HEAD,"unstable","failure");land.drain();
        execute("UPDATE llm_model SET pricing_mode='METERED' WHERE id=?",modelId);dispatcher.drain();
        handed(id,"land_fix_stopped");
        retry(id,"TEST-pricing entered").statusCode(200);
        WorkItemEvent gated=store.load(id);
        assertEquals("waiting_approval",gated.workflowStatus());assertEquals(HEAD,gated.gate().artifact(),"the approved head, not the fix's checkpoint");
        approve(id);
        assertEquals("land",store.load(id).phase());
    }
    // A fix that pushed and then stopped before its review left an unreviewed head on the pull request (A3).
    @Test void retryLandAfterAStoppedFixThatPushedIsRefused() throws Exception {
        String id=approved();openAt(HEAD,"unstable","failure");land.drain();
        dispatcher.drain();RunCommand.ExecuteWorkRun fix=heldCommands.getLast();
        saga.on(new RunResult.RunWorkReady(fix.runId(),fix.work(),FIXED,List.of("TEST-file"),Map.of("INPUT",7L),9));
        UUID attempt=verifyPassed(id);delivery.advance(attempt);
        saga.on(new RunResult.RunFinished(fix.runId(),"refs/heads/"+fix.execution().branch(),List.of("TEST-file"),List.of(),Map.of("INPUT",7L),false, List.of()));
        delivery.advance(attempt);
        assertEquals("review",store.load(id).phase(),store.load(id).reason());
        stopBeforeReview(id);
        WorkItemEvent item=store.load(id);
        assertEquals("land_fix_stopped",item.reason());assertEquals(HEAD,item.progress().execution().head());
        openAt(FIXED,"clean",null);long revision=store.history(id).size();
        retry(id,"TEST-retry note").statusCode(409).body("reason",is("land_head_moved"));
        assertEquals(revision,store.history(id).size());
        stop(id,"TEST-stop note").statusCode(200);
        assertEquals("land_stopped_by_operator",store.load(id).reason());
    }
    /** A limit reached as the fix enters review: the stop goes through decide, which hands the open fix over. */
    void stopBeforeReview(String id) {
        QuarkusTransaction.requiringNew().run(()->{
            try(var c=dataSource.getConnection()) {
                WorkItemTransitions.lockItem(c,id);var history=store.history(id);WorkItemEvent item=(WorkItemEvent)history.getLast().payload();
                transitions.decide(c,new WorkItemTransitions.Decision(history,WorkItemLifecycle.state(item,"stopped","policy_cap_reached","WORK_ITEM_REFUSED",item.gate(),item.progress().reserve(false)),
                        "TEST-stop-before-review:"+UUID.randomUUID()));
            }catch(Exception failure){throw new IllegalStateException(failure);}
        });
    }
    // The land gate says what will happen before anyone approves it (spec §7.10), with no land attempt yet.
    @Test void theLandGatePreviewNamesTheSettings() throws Exception {
        landSettings.save(repository,new dev.codespire.orchestrator.factory.LandSettings.Input(0,"rebase","close",2),"TEST-land-admin");
        String id=atLandGate();
        WorkItemResource.LandView preview=resource.get(id).land();
        assertNotNull(preview,"a land gate with no attempt still previews the land");
        assertEquals("rebase",preview.method());assertEquals("close",preview.ticketRule());assertNull(preview.branchDeleted());
        assertNull(preview.checks());assertFalse(preview.fixInProgress());
    }
    /**
     * The item says who answered or commanded land, by the name they signed in with, what each approval was for and
     * the note each command carried (live land acceptance, issues #62 and #66). The raw subject stays beside the name.
     */
    @Test void theItemNamesLandOperatorsTheirNotesAndTheApprovedHeads() throws Exception {
        executeWith("INSERT INTO operator_seen(oidc_subject,username,display_name) VALUES (?,?,?) ON CONFLICT (oidc_subject) DO UPDATE SET username=EXCLUDED.username,display_name=EXCLUDED.display_name",
                "TEST-land-admin","TEST-land-operator","TEST Land Operator");
        try {
            String id=handedBlocked();
            retry(id,"TEST-the code owners approved").statusCode(200);
            approve(id);land.drain();
            assertEquals("awaiting_input",store.load(id).workflowStatus(),store.load(id).reason());
            stop(id,"TEST-merging it by hand").statusCode(200);
            given().get("/api/work-items/"+id).then().statusCode(200)
                    .body("events.findAll{it.type=='GATE_RESOLVED' && it.phase=='land'}.gateArtifact",everyItem(is(HEAD)))
                    .body("events.findAll{it.type=='GATE_RESOLVED' && it.phase=='land'}.size()",is(2))
                    .body("events.find{it.type=='LAND_RETRY_REQUESTED'}.operator",is("TEST-land-admin"))
                    .body("events.find{it.type=='LAND_RETRY_REQUESTED'}.note",is("TEST-the code owners approved"))
                    .body("events.find{it.type=='LAND_STOPPED'}.operator",is("TEST-land-admin"))
                    .body("events.find{it.type=='LAND_STOPPED'}.note",is("TEST-merging it by hand"))
                    .body("operators.find{it.subject=='TEST-land-admin'}.displayName",is("TEST Land Operator"))
                    .body("operators.find{it.subject=='TEST-land-admin'}.username",is("TEST-land-operator"));
        } finally {
            executeWith("DELETE FROM operator_seen WHERE oidc_subject=?","TEST-land-admin");
        }
    }
}
