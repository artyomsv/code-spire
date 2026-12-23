package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkPublicationPermit;
import dev.codespire.contract.work.WorkRunBinding;
import dev.codespire.runtime.*;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import javax.sql.DataSource;
import java.sql.*;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
class WorkRunStoreTest {
    @Inject WorkRunStore store;
    @Inject HeldReleases releases;
    @Inject RunRuntime runtime;
    @Inject WorkPublicationClaims publications;
    @Inject WorkspaceLeases leases;
    @Inject HeldBuildUsers users;
    @Inject RunClaimStore claims;
    @Inject DataSource dataSource;
    @Inject com.fasterxml.jackson.databind.ObjectMapper mapper;
    @Inject dev.codespire.encryption.EncryptionService encryption;
    final List<String> ids = new ArrayList<>();

    @AfterEach void deleteExactFixtures() throws Exception {
        try(Connection c=dataSource.getConnection()) {
            for(String id:ids) {
                try(PreparedStatement ps=c.prepareStatement("DELETE FROM runworker.work_publication_revocation WHERE run_id=?")){ps.setString(1,id);ps.executeUpdate();}
                try(PreparedStatement ps=c.prepareStatement("DELETE FROM runworker.work_run WHERE run_id=?")){ps.setString(1,id);ps.executeUpdate();}
                try(PreparedStatement ps=c.prepareStatement("DELETE FROM runworker.run_claim WHERE run_id=?")){ps.setString(1,id);ps.executeUpdate();}
                try(PreparedStatement ps=c.prepareStatement("DELETE FROM runworker.run_lease WHERE run_id=?")){ps.setString(1,id);ps.executeUpdate();}
            }
        }
    }

    @Test void revocationCanCommitBeforeExecutionAndRedeliverIdempotently() {
        var command=command();var hold=new RunCommand.HoldWorkRun(command.runId(),command.work());
        store.revoke(hold);store.revoke(hold);assertTrue(store.find(command.runId()).isEmpty());
        assertTrue(store.revoked(command));assertFalse(claims.taken(command.runId(),RunDispatcher.CANCEL_SLOT));
        assertTrue(store.claim(command).isClaimed());assertTrue(store.revoked(store.find(command.runId()).orElseThrow().execution()));
    }
    @Test void anotherBuildBindingCannotRevokeThisRun() {
        var command=command();var original=command.work();
        var other=new WorkRunBinding(original.workItemId(),original.generation()+1,original.buildAttemptId(),original.preparationBinding());
        store.revoke(new RunCommand.HoldWorkRun(command.runId(),other));assertFalse(store.revoked(command));
        store.claim(command);store.saveUnit(command.runId(),unit(command.runId()));store.buildResult(ready(command));
        assertTrue(publications.claim(permit(command,command.work(),"b".repeat(40),Instant.now().minusSeconds(1),Instant.now().plusSeconds(60))));
    }

    @Test void claimAndEncryptedExecutionAreOneDurableDecision() throws Exception {
        var command=command();
        assertTrue(store.claim(command).isClaimed());
        assertTrue(claims.taken(command.runId(),RunDispatcher.EXECUTE_SLOT));
        assertEquals(HeldClaim.Answer.REDELIVERED,store.claim(command).answer());
        assertEquals(command,store.find(command.runId()).orElseThrow().execution());
        try(Connection c=dataSource.getConnection();PreparedStatement ps=c.prepareStatement("SELECT execution FROM runworker.work_run WHERE run_id=?")) {
            ps.setString(1,command.runId());
            try(ResultSet row=ps.executeQuery()) {assertTrue(row.next());assertFalse(new String(row.getBytes(1),java.nio.charset.StandardCharsets.UTF_8).contains("TEST-private-prompt"));}
        }
    }

    @Test void anExistingStandaloneClaimCannotBecomeAHeldBuild() {
        var command=command();
        assertTrue(claims.claim(command.runId(),RunDispatcher.EXECUTE_SLOT));
        assertEquals(HeldClaim.Answer.REDELIVERED,store.claim(command).answer());
        assertTrue(store.find(command.runId()).isEmpty());
    }

    @Test void topologyIsRetainedOnceWithItsOriginalLimitsAndEnvironment() {
        var command=command();store.claim(command);
        var unit=unit(command.runId());store.saveUnit(command.runId(),unit);
        assertEquals(unit,store.find(command.runId()).orElseThrow().unit());
        assertThrows(IllegalStateException.class,()->store.saveUnit(command.runId(),unit));
        assertEquals(unit,store.find(command.runId()).orElseThrow().unit());
    }

    @Test void topologyMustNameItsClaimedRun() {
        var command=command();store.claim(command);
        assertThrows(IllegalArgumentException.class,()->store.saveUnit(command.runId(),unit("TEST-other-run")));
        assertNull(store.find(command.runId()).orElseThrow().unit());
    }

    @Test void readyAndFinalResultsHaveSeparateRecoverableAcknowledgments() {
        var command=prepared();var ready=ready(command);store.buildResult(ready);
        assertEquals("ready",store.find(command.runId()).orElseThrow().state());
        assertEquals(List.of(ready),pending(command.runId()));
        // A second store instance represents lost worker memory; data and its encrypted decode remain real.
        WorkRunStore restarted=new WorkRunStore();restarted.dataSource=dataSource;restarted.mapper=mapper;restarted.encryption=encryption;
        assertEquals(ready,restarted.find(command.runId()).orElseThrow().ready());
        var finished=new RunResult.RunFinished(command.runId(),"refs/heads/spire/TEST-build",ready.changedPaths(),List.of(),ready.tokenUsage(),false, List.of());
        restarted.terminal(finished);
        assertEquals(List.of(ready,finished),pending(command.runId()));
        restarted.acknowledged(ready);
        assertEquals(List.of(finished),pending(command.runId()),"a ready ack cannot consume the terminal result");
        restarted.acknowledged(finished);
        assertEquals(List.of(),pending(command.runId()));
        restarted.terminal(new RunResult.RunFailed(command.runId(),"WORKER_FAILED","TEST late duplicate",false,null, List.of()));
        assertEquals(finished,restarted.find(command.runId()).orElseThrow().terminal(),"first terminal evidence remains stable");
    }

    @Test void aStoredReadyKeepsItsSummary() {
        // What recover() resends after a restart is what find() decodes: a summary dropped here never reaches the orchestrator.
        var command=prepared();var summary=new dev.codespire.contract.work.StepSummary(List.of("TEST-decision"),List.of("TEST-alternative"),List.of("TEST-deviation"));
        var ready=ready(command).withStepSummary(summary);store.buildResult(ready);
        WorkRunStore restarted=new WorkRunStore();restarted.dataSource=dataSource;restarted.mapper=mapper;restarted.encryption=encryption;
        var read=restarted.find(command.runId()).orElseThrow().ready();
        assertEquals(summary,read.stepSummary());assertEquals(ready,read);
    }

    /** An empty step's flag and its start survive a restart (M4 slice 3, §6.7): recover() resends what find() decodes. */
    @Test void aStoredReadyKeepsItsEmptyFlag() {
        var command=prepared();
        var ready=ready(command).withStartFromHead("b".repeat(40)).withEmpty(true);store.buildResult(ready);
        WorkRunStore restarted=new WorkRunStore();restarted.dataSource=dataSource;restarted.mapper=mapper;restarted.encryption=encryption;
        var read=restarted.find(command.runId()).orElseThrow().ready();
        assertTrue(read.empty());assertEquals("b".repeat(40),read.startFromHead());assertEquals(ready,read);
    }

    @Test void aReadyResultCannotClaimAnotherPreparation() {
        var command=prepared();
        var wrong=new WorkRunBinding(command.work().workItemId(),command.work().generation(),command.work().buildAttemptId(),"f".repeat(64));
        assertThrows(IllegalStateException.class,()->store.buildResult(new RunResult.RunWorkReady(command.runId(),wrong,"b".repeat(40),List.of(),null,1)));
        assertEquals("building",store.find(command.runId()).orElseThrow().state());
        assertTrue(pending(command.runId()).isEmpty());
    }

    @Test void readinessCannotPrecedeTheRetainedTopology() {
        var command=command();store.claim(command);
        assertThrows(IllegalStateException.class,()->store.buildResult(ready(command)));
        assertEquals("building",store.find(command.runId()).orElseThrow().state());
        assertTrue(pending(command.runId()).isEmpty());
    }

    @Test void aNewPermitMustConsumeTheExactParkedAttemptOnce() {
        var command = prepared();
        var ready = ready(command);
        String id = command.runId();
        store.recordUnit(id, "TEST-unit");
        store.buildResult(ready);
        Instant now = Instant.now();
        var first = permit(command, command.work(), ready.head(), now.minusSeconds(1), now.plusSeconds(60))
                .permit().onExistingBranch("a".repeat(40), null).forReviewFix();
        var original = new RunCommand.PublishWorkRun(id, first, "TEST-old");
        assertTrue(publications.claim(original));
        var held = store.find(id).orElseThrow();
        assertTrue(store.park(held));
        store.checked(held, true);
        var next = permit(command, command.work(), ready.head(), now.minusSeconds(1), now.plusSeconds(60))
                .permit().onExistingBranch(first.expectedRemoteHead(), null).forReviewFix();
        assertFalse(publications.claim(new RunCommand.PublishWorkRun(id, next.afterParking(UUID.randomUUID()), "TEST")));
        var expired = permit(command, command.work(), ready.head(), now.minusSeconds(60), now.minusSeconds(1))
                .permit().onExistingBranch(first.expectedRemoteHead(), null).forReviewFix().afterParking(first.deliveryAttemptId());
        assertFalse(publications.claim(new RunCommand.PublishWorkRun(id, expired, "TEST")));
        var retry = new RunCommand.PublishWorkRun(id, next.afterParking(first.deliveryAttemptId()), "TEST-new");
        var restarted = new WorkRunStore();
        restarted.dataSource = dataSource;
        restarted.mapper = mapper;
        restarted.encryption = encryption;
        restarted.runtime = runtime;
        restarted.leases = leases;
        var afterRestart = new WorkPublicationClaims();
        afterRestart.dataSource = dataSource;
        afterRestart.store = restarted;
        afterRestart.leases = leases;
        afterRestart.users = users;
        assertTrue(afterRestart.claim(retry));
        assertFalse(publications.claim(retry));
        assertFalse(store.park(held));
        assertFalse(store.finish(new RunResult.RunFailed(id, "CANCELLED", "TEST", false, null, List.of()), first.deliveryAttemptId()));
        var current = store.find(id).orElseThrow();
        assertEquals(retry, current.permit());
        assertTrue(store.park(current));
        store.checked(current, true);
        assertFalse(publications.claim(original));
        assertFalse(publications.claim(retry));
        assertEquals(ready, store.find(id).orElseThrow().ready());
    }

    @Test void aSpentPermitAndItsOutboxSurviveBothCrashWindows() {
        var command = prepared();
        String id = command.runId();
        var ready = ready(command);
        store.recordUnit(id, "TEST-unit");
        store.buildResult(ready);
        store.acknowledged(ready);
        var original = permit(command, command.work(), ready.head(), Instant.now().minusSeconds(1), Instant.now().plusSeconds(60));
        var permit = original.permit().onExistingBranch("a".repeat(40), "c".repeat(40)).forReviewFix();
        var request = new RunCommand.PublishWorkRun(id, permit, original.scmCredential());
        assertTrue(publications.claim(request));
        var publishing = store.find(id).orElseThrow();
        store.cancelReady(new RunResult.RunFailed(id, "CANCELLED", "TEST-stale", false, ready.tokenUsage(), List.of()));
        assertEquals("publishing", store.find(id).orElseThrow().state());
        assertTrue(store.park(publishing));
        assertFalse(store.park(publishing));

        var restarted = new WorkRunStore();
        restarted.dataSource = dataSource;
        restarted.mapper = mapper;
        restarted.encryption = encryption;
        restarted.runtime = runtime;
        var parked = restarted.find(id).orElseThrow();
        assertEquals("parked", parked.state());
        assertEquals(ready, parked.ready());
        assertEquals(request, parked.permit());
        assertEquals("TEST-unit", parked.unitId());
        assertEquals(unit(id), parked.unit());
        assertEquals(command, parked.execution());
        assertFalse(parked.parkedChecked());
        assertTrue(pending(id).isEmpty(), "storage must be checked before advertising availability");
        assertFalse(publications.claim(request));
        assertFalse(restarted.claimPublicationRecovery(id, Instant.now().plusSeconds(60)));
        assertFalse(releases.stillDue(id));
        assertFalse(restarted.awaitingRelease().contains(parked));
        var cancelled = new RunResult.RunFailed(id, "CANCELLED", "TEST-stop", false, ready.tokenUsage(), List.of());
        restarted.terminal(cancelled);
        assertNull(store.find(id).orElseThrow().terminal());

        restarted.checked(parked, true);
        var notice = new dev.codespire.contract.event.RunPublicationParked(id, command.work(), permit.deliveryAttemptId(),
                ready.head(), permit.expectedRemoteHead(), true);
        assertEquals(List.of(notice), pending(id));
        assertTrue(restarted.pendingResults().contains(notice), "a crash after send repeats the same notification");
        restarted.acknowledged(notice);
        assertTrue(pending(id).isEmpty());
        assertEquals("parked", store.find(id).orElseThrow().state());
        restarted.checked(parked, false);
        store.acknowledged(notice);
        store.checked(parked, true);
        assertFalse(assertInstanceOf(dev.codespire.contract.event.RunPublicationParked.class, pending(id).getFirst()).available());
        store.revoke(new RunCommand.HoldWorkRun(id, command.work()));
        restarted.dropParked(parked, cancelled);
        assertEquals(List.of(cancelled), pending(id));
        assertTrue(store.awaitingRelease().stream().anyMatch(row -> id.equals(row.execution().runId())));
        assertFalse(publications.claim(request));
    }

    @Test void publicationClaimCommitsThePermitBeforeAnyIo() {
        var command=prepared();store.buildResult(ready(command));
        var request=permit(command,command.work(),"b".repeat(40),Instant.now().minusSeconds(5),Instant.now().plusSeconds(60));
        assertTrue(publications.claim(request));
        var persisted=store.find(command.runId()).orElseThrow();
        assertEquals("publishing",persisted.state());assertEquals(request,persisted.permit());
        assertFalse(publications.claim(request),"a duplicate observes the claimed publisher; it cannot claim a second one");
    }

    @Test void aPermitNeedsTheMatchingGenerationBuildAndHead() {
        var command=prepared();store.buildResult(ready(command));
        List<WorkRunBinding> wrong=List.of(
                new WorkRunBinding("TEST-another-item",1,command.work().buildAttemptId(),command.work().preparationBinding()),
                new WorkRunBinding(command.work().workItemId(),2,command.work().buildAttemptId(),command.work().preparationBinding()),
                new WorkRunBinding(command.work().workItemId(),1,UUID.randomUUID(),command.work().preparationBinding()),
                new WorkRunBinding(command.work().workItemId(),1,command.work().buildAttemptId(),"c".repeat(64)));
        for(var binding:wrong)assertFalse(publications.claim(permit(command,binding,"b".repeat(40),Instant.now().minusSeconds(5),Instant.now().plusSeconds(60))));
        assertFalse(publications.claim(permit(command,command.work(),"c".repeat(40),Instant.now().minusSeconds(5),Instant.now().plusSeconds(60))));
        assertEquals("ready",store.find(command.runId()).orElseThrow().state());
        assertNull(store.find(command.runId()).orElseThrow().permit());
    }

    @Test void expiredOrFuturePermitsCannotClaimPublication() {
        var command=prepared();store.buildResult(ready(command));
        assertFalse(publications.claim(permit(command,command.work(),"b".repeat(40),Instant.now().minusSeconds(60),Instant.now().minusSeconds(1))));
        assertFalse(publications.claim(permit(command,command.work(),"b".repeat(40),Instant.now().plusSeconds(60),Instant.now().plusSeconds(120))));
        assertEquals("ready",store.find(command.runId()).orElseThrow().state());
        assertNull(store.find(command.runId()).orElseThrow().permit());
    }

    @Test void aDurableCancellationBlocksAnOtherwiseValidPermit() {
        var command=prepared();store.buildResult(ready(command));
        claims.claim(command.runId(),RunDispatcher.CANCEL_SLOT);
        assertFalse(publications.claim(permit(command,command.work(),"b".repeat(40),Instant.now().minusSeconds(5),Instant.now().plusSeconds(60))));
        assertEquals("ready",store.find(command.runId()).orElseThrow().state());
        assertNull(store.find(command.runId()).orElseThrow().permit());
    }

    @Test void recoveryCannotTakeAFreshPublicationOwner() throws Exception {
        var command=prepared();store.buildResult(ready(command));
        assertTrue(publications.claim(permit(command,command.work(),"b".repeat(40),Instant.now().minusSeconds(1),Instant.now().plusSeconds(60))));
        assertFalse(store.claimPublicationRecovery(command.runId(),Instant.now().minusSeconds(60)));
        try(var c=dataSource.getConnection();var ps=c.prepareStatement("UPDATE runworker.run_lease SET preserved_at=now() WHERE run_id=?")) {
            ps.setString(1,command.runId());assertEquals(1,ps.executeUpdate());
        }
        assertTrue(store.claimPublicationRecovery(command.runId(),Instant.now().minusSeconds(60)));
        assertFalse(store.claimPublicationRecovery(command.runId(),Instant.now().minusSeconds(60)),"Taking recovery clears the preserved marker");
    }
    @Test void recoveryCanTakeADeadPublicationOwner() throws Exception {
        var command=prepared();store.buildResult(ready(command));
        assertTrue(publications.claim(permit(command,command.work(),"b".repeat(40),Instant.now().minusSeconds(1),Instant.now().plusSeconds(60))));
        try(var c=dataSource.getConnection();var ps=c.prepareStatement("UPDATE runworker.run_lease SET heartbeat_at=now()-interval '2 minutes' WHERE run_id=?")) {
            ps.setString(1,command.runId());assertEquals(1,ps.executeUpdate());
        }
        assertTrue(store.claimPublicationRecovery(command.runId(),Instant.now().minusSeconds(60)));
        assertFalse(store.claimPublicationRecovery(command.runId(),Instant.now().minusSeconds(60)),"Taking recovery refreshes the heartbeat");
    }
    @Test void anUnclaimedReadyBuildCannotBecomePublicationRecovery() {
        var command=prepared();store.buildResult(ready(command));
        assertFalse(store.claimPublicationRecovery(command.runId(),Instant.now()));
        assertEquals("ready",store.find(command.runId()).orElseThrow().state());
    }
    @Test void staleBuildRecoveryCannotOverwriteCommittedReadiness() {
        var command=prepared();store.buildResult(ready(command));
        store.abandonBuild(new RunResult.RunFailed(command.runId(),"SALVAGE_FAILED","TEST old observation",false,null, List.of()));
        assertEquals("ready",store.find(command.runId()).orElseThrow().state());assertNull(store.find(command.runId()).orElseThrow().terminal());
    }
    @Test void readinessIsWrittenOnlyOnce() {
        var command=prepared();var original=ready(command);store.buildResult(original);
        assertThrows(IllegalStateException.class,()->store.buildResult(new RunResult.RunWorkReady(command.runId(),command.work(),"c".repeat(40),List.of(),null,2)));
        assertEquals(original,store.find(command.runId()).orElseThrow().ready());
    }
    @Test void onlyObservedSuccessfulPublicationSchedulesDeletion() {
        var command=prepared();store.buildResult(ready(command));
        store.terminal(new RunResult.RunFinished(command.runId(),"refs/heads/spire/TEST-build",List.of(),List.of(),Map.of("INPUT",7L),false, List.of()));
        assertTrue(store.awaitingRelease().stream().anyMatch(held->held.execution().runId().equals(command.runId())));
        store.released(command.runId());assertTrue(store.awaitingRelease().stream().noneMatch(held->held.execution().runId().equals(command.runId())));
        for(int shape=0;shape<3;shape++) {
            var other=prepared();store.buildResult(ready(other));
            var terminal=new RunResult.RunFinished(other.runId(),shape==1?"refs/heads/spire/TEST-build":null,List.of(),
                    shape==2?List.of(new RunResult.BlockedChange("TEST-protected","MODIFY")):List.of(),Map.of("INPUT",7L),false, List.of()).withAgentUnobserved(shape==1);
            store.terminal(terminal);
            assertTrue(store.awaitingRelease().stream().noneMatch(held->held.execution().runId().equals(other.runId())),"Unsafe terminal shape "+shape+" must retain work");
        }
    }

    /** Review of PR #184 (M-3): a retired build's workspace stays owed until it is actually removed. */
    @Test void aRetiredBuildAwaitsReleaseUntilItsWorkspaceIsRemoved() {
        var command=prepared();store.buildResult(ready(command));
        assertTrue(store.retire(command.runId(),new RunResult.RunFailed(command.runId(),"CANCELLED","TEST superseded",false,null, List.of())));
        assertTrue(store.awaitingRelease().stream().anyMatch(held->held.execution().runId().equals(command.runId())),"a crash before removal must leave the removal owed");
        store.released(command.runId());
        assertTrue(store.awaitingRelease().stream().noneMatch(held->held.execution().runId().equals(command.runId())));
    }

    private List<RunResult> pending(String id){return store.pendingResults().stream().filter(r->r.runId().equals(id)).toList();}
    private RunCommand.ExecuteWorkRun prepared(){var command=command();store.claim(command);store.saveUnit(command.runId(),unit(command.runId()));return command;}
    private RunResult.RunWorkReady ready(RunCommand.ExecuteWorkRun command){return new RunResult.RunWorkReady(command.runId(),command.work(),"b".repeat(40),List.of("TEST-file"),Map.of("INPUT",7L),12);}
    private RunCommand.PublishWorkRun permit(RunCommand.ExecuteWorkRun command,WorkRunBinding work,String head,Instant issued,Instant expiry){return new RunCommand.PublishWorkRun(command.runId(),new WorkPublicationPermit(work,UUID.randomUUID(),head,issued,expiry,List.of("TEST-protected/**")),"TEST-rotated-ciphertext");}
    private RunCommand.ExecuteWorkRun command() {
        String id="TEST-work-store-"+UUID.randomUUID();ids.add(id);
        var execution=new RunCommand.ExecuteRun(id,new dev.codespire.contract.scm.RepoRef("TEST-workspace","TEST-repo"),
                "https://example.invalid/TEST/repo.git","main","a".repeat(40),"spire/TEST-build",
                "TEST-private-prompt","TEST-harness","TEST-model","TEST-agent-image",List.of(),60,"TEST-scm-ciphertext","TEST-harness-ciphertext");
        return new RunCommand.ExecuteWorkRun(execution,new WorkRunBinding("TEST-item",1,UUID.randomUUID(),"a".repeat(64)));
    }
    private RunUnitSpec unit(String id) {
        var part=new ContainerSpec("TEST-image",List.of("TEST-command"),Map.of("TEST_SECRET","TEST-private-key"),List.of());
        return new RunUnitSpec(id,part,part,part,EnterpriseEnvironment.NONE, EgressPolicy.OFF,64*1024*1024,500_000_000,16*1024*1024,Duration.ofSeconds(60));
    }
}
