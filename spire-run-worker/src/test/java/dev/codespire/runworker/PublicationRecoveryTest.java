package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkPublicationPermit;
import dev.codespire.runtime.*;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.junit.jupiter.api.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.*;
import static org.junit.jupiter.api.Assertions.*;

class PublicationRecoveryTest extends WorkWorkerFixture {
    private void unresolvedRepair() throws Exception {
        var fixture = new HeldRunUnitBuilderTest();
        stored = new RunCommand.ExecuteWorkRun(fixture.landFix(command.runId()).execution(), command.work());
        retained = fixture.builder.builtHeld(stored, new dev.codespire.harness.codex.CodexAdapter()).unit();
        fixture.successors.publisherImage = "TEST-observer-image";
        worker.successors = fixture.successors;
        permit = new RunCommand.PublishWorkRun(command.runId(), permit.permit()
                .onExistingBranch(stored.execution().baseCommit(), null).forReviewFix(),
                fixture.scm(command.runId(), "TEST-current-secret"));
        publisherLines = List.of("""
                {"event":"failed","cause":"REFUSAL_UNRESOLVED","detail":"INTERNAL"}""", """
                {"event":"failed","cause":"PERMITTED_HEAD_UNAVAILABLE"}""");
    }

    @Test void aMissingBuildLinkReturnsAnUnusedRepairPermit() throws Exception {
        unresolvedRepair();
        runtime.takesBack = true;
        var successors = worker.successors;
        worker.successors = new HeldUnitSuccessors() {
            @Override public RunUnitSpec publication(RunUnitSpec unit, RunCommand.ExecuteWorkRun run,
                                                      RunCommand.PublishWorkRun request) {
                throw UnitNotStartedException.runtime("TEST no link");
            }
            @Override RunUnitSpec withoutItsBuild(RunUnitSpec unit, RunCommand.ExecuteWorkRun run,
                                                   RunCommand.PublishWorkRun request) {
                return successors.withoutItsBuild(unit, run, request);
            }
        };
        state = "publishing";
        new HeldPublication(worker, runtime).publish(store.find(command.runId()).orElseThrow(),
                new RunHandle(command.runId(), "TEST-unit"));
        assertEquals(1, publications);
        assertTrue(declined.isDeclined(permit));
        assertNull(terminal);
    }

    @Test void storeOnlyParkingRetiresTheLocalWriterBeforeReporting() throws Exception {
        unresolvedRepair();
        runtime.readable = false;
        builds.answer = StoreAnswer.THERE;
        publisherLines = List.of("""
                {"event":"failed","cause":"PUSH_REJECTED","detail":"INTERNAL","unchanged":true}""");
        worker.publish(permit);
        assertTrue(events.contains("writer-retired"));
        assertTrue(events.indexOf("writer-retired") < events.indexOf("checked"));
        assertTrue(assertInstanceOf(dev.codespire.contract.event.RunPublicationParked.class, reported.getFirst()).available());
    }

    @Test void storedObjectCannotReplaceALostAnchorAtSendOrInspection() throws Exception {
        unresolvedRepair();
        runtime.readable = false;
        builds.answer = StoreAnswer.THERE;
        publisherLines = List.of("""
                {"event":"failed","cause":"PUSH_REJECTED","detail":"INTERNAL","unchanged":true}""");
        worker.publish(permit);
        parkedNotices = List.of(reported.getFirst());
        reported.clear();
        present = false;
        var parked = new ParkedPublication(worker);
        parked.flush();
        assertTrue(reported.isEmpty());
        parked.check(store.find(command.runId()).orElseThrow(), runtime);
        assertFalse(assertInstanceOf(dev.codespire.contract.event.RunPublicationParked.class, pending.getLast()).available());
    }

    private void expireWriter() {
        var now = Instant.now();
        permit = new RunCommand.PublishWorkRun(command.runId(), new WorkPublicationPermit(command.work(),
                permit.permit().deliveryAttemptId(), ready.head(), now.minusSeconds(90), now.minusSeconds(30),
                List.of()).onExistingBranch(stored.execution().baseCommit(), null).forReviewFix(), permit.scmCredential());
    }

    @Test void unreadPodWaitsForExpiryAndAConclusiveRead() throws Exception {
        unresolvedRepair();
        publisherLines = List.of("""
                {"event":"failed","cause":"PUBLICATION_UNKNOWN","detail":"TEST-secret"}""");
        finalization = Finalization.salvaged(1, "unknown");
        worker.publish(permit);
        worker.recover();
        assertEquals("publishing", state);
        assertEquals(0, probes);
        expireWriter();
        worker.recover();
        assertNull(terminal);
        assertEquals(1, probes);
        observationLines = List.of("""
                {"event":"pushed","ref":"refs/heads/spire/work-TEST"}""");
        worker.recover();
        assertInstanceOf(RunResult.RunFinished.class, terminal);
        assertEquals(2, probes);
        assertEquals(1, publicationClaims);
    }

    @Test void unchangedHeadAfterMissingWriterProvesNonDelivery() throws Exception {
        unresolvedRepair();
        publisherLines = List.of();
        worker.publish(permit);
        expireWriter();
        observationLines = List.of("""
                {"event":"failed","cause":"REMOTE_HEAD_UNCHANGED"}""");
        worker.recover();
        var failed = assertInstanceOf(RunResult.RunFailed.class, terminal);
        assertEquals("PUBLISHER_FAILED", failed.cause());
        assertEquals(permit.permit().deliveryAttemptId(), failed.unpublishedAttemptId());
        assertEquals(false, failed.facts().pushed());
        assertEquals(ready.tokenUsage(), failed.tokenUsage());
    }

    @Test void transportNeedsAnExplicitUnchangedBranch() throws Exception {
        unresolvedRepair();
        publisherLines = List.of("""
                {"event":"failed","cause":"PUSH_TRANSPORT_FAILED"}""");
        worker.publish(permit);
        assertNull(terminal);
        observationLines = List.of("""
                {"event":"failed","cause":"REMOTE_HEAD_UNCHANGED"}""");
        worker.recover();
        assertEquals(permit.permit().deliveryAttemptId(), assertInstanceOf(RunResult.RunFailed.class, terminal).unpublishedAttemptId());
    }

    @Test void confirmedTransportFailureNamesTheUnpublishedAttempt() throws Exception {
        unresolvedRepair();
        publisherLines = List.of("""
                {"event":"failed","cause":"PUSH_TRANSPORT_FAILED","unchanged":true}""");
        worker.publish(permit);
        var failed = assertInstanceOf(RunResult.RunFailed.class, terminal);
        assertEquals("PUSH_TRANSPORT_FAILED", failed.cause());
        assertEquals(permit.permit().deliveryAttemptId(), failed.unpublishedAttemptId());
        assertEquals(0, probes);
    }

    @Test void redeliveryAcknowledgesTheDurableClaimWithoutStartingAnotherWriter() throws Exception {
        unresolvedRepair();
        worker.publish(permit);
        worker.publish(permit);
        assertEquals(2, Collections.frequency(events, "accepted"));
        assertEquals(1, publicationClaims);
        assertEquals(1, publications);
    }

    @Test void aLegacyTransportFailureCannotHideADeliveredHead() throws Exception {
        unresolvedRepair();
        publisherLines = List.of("""
                {"event":"failed","cause":"PUSH_FAILED","detail":"TEST-secret"}""");
        worker.publish(permit);
        assertNull(terminal);
        observationLines = List.of("""
                {"event":"pushed","ref":"refs/heads/spire/work-TEST"}""");
        worker.recover();
        assertInstanceOf(RunResult.RunFinished.class, terminal);
        assertEquals(1, probes);
    }

    @Test void aDelayedClaimantCannotStartTheWriterOfAnotherAttempt() throws Exception {
        unresolvedRepair();
        var delayed = permit;
        permit = new RunCommand.PublishWorkRun(command.runId(), new WorkPublicationPermit(command.work(),
                UUID.randomUUID(), ready.head(), Instant.now(), Instant.now().plusSeconds(60), List.of())
                .onExistingBranch(stored.execution().baseCommit(), null).forReviewFix()
                .afterParking(delayed.permit().deliveryAttemptId()), delayed.scmCredential());
        // The fake claim succeeds, but the durable read already names the next attempt.
        worker.publish(delayed);
        assertEquals(1, publicationClaims);
        assertEquals(0, publications);
        assertNull(terminal);
    }

    @Test void anUnchangedProbeRecoversTheRefusalAndUsage() throws Exception {
        unresolvedRepair();
        worker.publish(permit);
        observationLines = List.of("""
                {"event":"failed","cause":"REMOTE_HEAD_UNCHANGED"}""");
        worker.recover();
        assertNull(terminal);
        var result = assertInstanceOf(dev.codespire.contract.event.RunPublicationParked.class, reported.getFirst());
        assertTrue(result.available());
        assertEquals(permit.permit().deliveryAttemptId(), result.deliveryAttemptId());
        assertEquals(ready.head(), result.head());
        assertEquals("parked", state);
        assertEquals(0, deletions);
        assertEquals(0, launches);
    }

    @Test void anInternalCategoryAloneIsNotProofOfNonDelivery() throws Exception {
        unresolvedRepair();
        publisherLines = List.of("""
                {"event":"failed","cause":"PUSH_REJECTED","detail":"INTERNAL"}""");
        worker.publish(permit);
        worker.recover();
        assertEquals("publishing", state);
        assertTrue(reported.isEmpty());
        assertEquals(1, probes);
        assertEquals(0, deletions);
    }

    @Test void exhaustedRepairSurvivesAFailedSendUntilStop() throws Exception {
        unresolvedRepair();
        publisherLines = List.of("""
                {"event":"failed","cause":"PUSH_REJECTED","detail":"INTERNAL","unchanged":true}""");
        reportAccepted = false;
        worker.publish(permit);
        assertEquals("parked", state);
        assertTrue(events.indexOf("park") < events.indexOf("checked"));
        reportAccepted = true;
        worker.recover();
        assertEquals(2, reported.size());
        assertEquals(reported.getFirst(), reported.getLast());
        assertNull(terminal);
        assertEquals(0, deletions);
        revoked = true;
        worker.recover();
        assertEquals("CANCELLED", assertInstanceOf(RunResult.RunFailed.class, terminal).cause());
        assertEquals(1, publications);
        assertTrue(((RunResult.RunFailed) terminal).detail().contains("queued for release"));
        assertEquals(0, launches);
    }

    @Test void lostStorageWithdrawsAvailabilityWithoutRunningAnotherPublisher() throws Exception {
        unresolvedRepair();
        publisherLines = List.of("""
                {"event":"failed","cause":"PUSH_REJECTED","detail":"INTERNAL","unchanged":true}""");
        worker.publish(permit);
        present = false;
        worker.recover();
        assertFalse(assertInstanceOf(dev.codespire.contract.event.RunPublicationParked.class, reported.getLast()).available());
        assertEquals(1, publications);
    }

    @Test void anUnresolvedRepairIsObservedReadOnlyUntilDeliveryIsKnown() throws Exception {
        unresolvedRepair();
        worker.publish(permit);
        assertEquals("publishing", state);
        assertNull(terminal);
        worker.recover();
        assertNull(terminal);
        assertEquals(0, deletions);
        observationLines = List.of("""
                {"event":"pushed","ref":"refs/heads/spire/work-TEST"}""", """
                {"event":"failed","cause":"PUBLISHER_FAILED"}""");
        worker.recover();
        worker.recover();
        assertEquals(2, probes);
        var finished = assertInstanceOf(RunResult.RunFinished.class, terminal);
        assertEquals("refs/heads/spire/work-TEST", finished.pushedRef());
        assertEquals(ready.tokenUsage(), finished.tokenUsage());
        assertEquals(List.of(finished), reported);
        assertEquals(1, deletions);
        assertEquals(0, launches);
    }


    @Test void legacyRefusalWithoutStorageNeedsAReadBeforeSettlement() throws Exception {
        unresolvedRepair();
        publisherLines = List.of("""
                {"event":"failed","cause":"PUSH_REJECTED","detail":"TEST-secret"}""");
        worker.publish(permit);
        assertNull(terminal);
        present = false;
        observationLines = List.of("""
                {"event":"failed","cause":"REMOTE_HEAD_UNCHANGED"}""");
        worker.recover();
        var failed = assertInstanceOf(RunResult.RunFailed.class, terminal);
        assertEquals("UNKNOWN", failed.detail());
        assertEquals(permit.permit().deliveryAttemptId(), failed.unpublishedAttemptId());
        assertEquals(1, probes);
    }

    @Test void lostHandoffPrecedesAnyWrite() throws Exception {
        unresolvedRepair();
        publisherLines = List.of("""
                {"event":"failed","cause":"HANDOFF_LOST"}""");
        worker.publish(permit);
        assertEquals("CHECKPOINT_MISSING", assertInstanceOf(RunResult.RunFailed.class, terminal).cause());
        assertEquals(0, probes);
    }
}
