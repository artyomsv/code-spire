package dev.codespire.runworker;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.*;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.work.*;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.harness.codex.CodexAdapter;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.RunUnitSpec;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class HeldRunUnitBuilderTest {
    final ObjectMapper mapper=new ObjectMapper();
    final EncryptionService encryption=new EncryptionService(EncryptionService.generateKeysetBase64());
    final WorkRunBinding binding=new WorkRunBinding("TEST-work",1,UUID.randomUUID(),"a".repeat(64));
    final RunUnitBuilder builder=new RunUnitBuilder();
    final HeldUnitSuccessors successors=new HeldUnitSuccessors();
    HeldRunUnitBuilderTest(){
        builder.credentials=new Credentials();builder.credentials.encryption=encryption;builder.credentials.mapper=mapper;
        builder.enterprise=RunLauncherTest.noCorporateEnvironment();builder.publisherImage="TEST-original-publisher";builder.maxWallClockSeconds=3600;
        builder.egressMode=EgressPolicy.Mode.OFF;builder.runtime=new RunLauncherTest.FakeRuntime();
        successors.credentials=builder.credentials;successors.enterprise=builder.enterprise;successors.publisherImage=builder.publisherImage;successors.maxWallClockSeconds=builder.maxWallClockSeconds;successors.reads=new FakeStoredReads();
    }
    String scm(String id,String secret) throws Exception {return encryption.encryptString(mapper.writeValueAsString(new MachineAccountCredential("TEST-bot",secret)),RunCommand.scmCredentialAad(id));}
    RunCommand.ExecuteWorkRun command(String id,String harness) throws Exception {
        return new RunCommand.ExecuteWorkRun(new RunCommand.ExecuteRun(id,new RepoRef("TEST-work","app"),"https://forge.example.test/TEST/app.git","main","b".repeat(40),
                "spire/TEST-build","TEST task","codex","TEST-model","TEST-image",List.of("TEST-original/**"),60,scm(id,"TEST-original-secret"),harness),binding);
    }
    RunCommand.PublishWorkRun permit(String id,WorkRunBinding work) throws Exception {
        return new RunCommand.PublishWorkRun(id,new WorkPublicationPermit(work,UUID.randomUUID(),"c".repeat(40),Instant.parse("2026-09-14T01:00:00Z"),
                Instant.parse("2026-09-14T01:00:30Z"),List.of("TEST-current/**")),scm(id,"TEST-current-secret"));
    }
    @Test void heldTopologyUsesTheDistinctPublisher(){var unit=assertDoesNotThrow(()->builder.builtHeld(command("TEST-run",null),new CodexAdapter()).unit());assertEquals(List.of("spire-publish-held"),unit.publisher().argv());}
    /** An arm that clones through a fetch proxy refuses a unit that names no host for it; the permit's unit keeps it. */
    @Test void aHeldUnitNamesItsForgeAsTheFetchHostAndItsPublicationKeepsIt() throws Exception {
        var original=command("TEST-run",null);var held=builder.builtHeld(original,new CodexAdapter()).unit();
        assertEquals(Set.of("forge.example.test"),held.fetchHosts());
        assertEquals(Set.of("forge.example.test"),successors.publication(held,original,permit(original.runId(),binding)).fetchHosts());
    }
    @Test void publicationRequiresTheRetainedUnitIdentity() throws Exception {
        var original=command("TEST-run",null);var held=builder.builtHeld(command("TEST-other",null),new CodexAdapter()).unit();var permit=permit(original.runId(),binding);
        assertThrows(IllegalArgumentException.class,()->successors.publication(held,original,permit));
    }
    @Test void publicationRequiresTheOriginalCommandIdentity() throws Exception {
        var original=command("TEST-other",null);var held=builder.builtHeld(command("TEST-run",null),new CodexAdapter()).unit();var permit=permit("TEST-run",binding);
        assertThrows(IllegalArgumentException.class,()->successors.publication(held,original,permit));
    }
    @Test void publicationRequiresTheOriginalWorkBinding() throws Exception {
        var original=command("TEST-run",null);var held=builder.builtHeld(original,new CodexAdapter()).unit();
        var permit=permit(original.runId(),new WorkRunBinding("TEST-other-item",1,binding.buildAttemptId(),binding.preparationBinding()));
        assertThrows(IllegalArgumentException.class,()->successors.publication(held,original,permit));
    }
    @Test void publicationDecryptsOnlyTheFreshScmCredential() throws Exception {
        var original=command("TEST-run",null);var held=builder.builtHeld(original,new CodexAdapter()).unit();var request=permit(original.runId(),binding);
        var noReusableHarness=command("TEST-run","TEST-invalid-old-harness-ciphertext");
        var resumed=assertDoesNotThrow(()->successors.publication(held,noReusableHarness,request));
        assertEquals("TEST-current-secret",resumed.publisher().environment().get("SPIRE_GIT_SECRET"));
        assertFalse(resumed.publisher().environment().containsValue("TEST-original-secret"));
        assertFalse(resumed.publisher().environment().containsValue("TEST-invalid-old-harness-ciphertext"));
    }
    @Test void publicationPreservesBothProtectedPathFloors() throws Exception {
        var original=command("TEST-run",null);var held=builder.builtHeld(original,new CodexAdapter()).unit();var resumed=successors.publication(held,original,permit(original.runId(),binding));
        assertEquals(Set.of("TEST-original/**","TEST-current/**"),Set.of(resumed.publisher().environment().get("SPIRE_PROTECTED_PATHS").split(",")));
    }
    @Test void theTrustedPublisherReceivesTheExactHeadAndLeaseWindow() throws Exception {
        var original=command("TEST-run",null);var held=builder.builtHeld(original,new CodexAdapter()).unit();var request=permit(original.runId(),binding);var resumed=successors.publication(held,original,request);
        assertEquals(List.of("spire-publish-permitted"),resumed.publisher().argv());
        assertEquals(request.permit().head(),resumed.publisher().environment().get("SPIRE_PERMITTED_HEAD"));
        assertEquals(request.permit().issuedAt().toString(),resumed.publisher().environment().get("SPIRE_PERMIT_ISSUED_AT"));
        assertEquals(request.permit().expiresAt().toString(),resumed.publisher().environment().get("SPIRE_PERMIT_EXPIRES_AT"));
    }
    @Test void publicationKeepsTheOriginalImageTopologyAndBudgets() throws Exception {
        var original=command("TEST-run",null);var held=builder.builtHeld(original,new CodexAdapter()).unit();builder.publisherImage="TEST-new-deployment-image";
        var resumed=successors.publication(held,original,permit(original.runId(),binding));
        assertEquals(held.publisher().image(),resumed.publisher().image());assertEquals(held.publisher().mounts(),resumed.publisher().mounts());
        assertEquals(held.init(),resumed.init());assertEquals(held.agent(),resumed.agent());assertEquals(held.enterprise(),resumed.enterprise());
        assertEquals(held.memoryBytes(),resumed.memoryBytes());assertEquals(held.nanoCpus(),resumed.nanoCpus());assertEquals(held.diskBytes(),resumed.diskBytes());assertEquals(held.wallClock(),resumed.wallClock());
    }
    /** A held build's agent is behind the proxy like any other, and resuming its publisher keeps the unit's egress, not today's setting. */
    @Test void publicationKeepsTheHeldUnitsEgress() throws Exception {
        builder.egressMode=EgressPolicy.Mode.REPORT;
        var original=command("TEST-run",null);var held=builder.builtHeld(original,new CodexAdapter()).unit();
        assertEquals(EgressPolicy.Mode.REPORT,held.egress().mode());
        builder.egressMode=EgressPolicy.Mode.OFF;
        var resumed=successors.publication(held,original,permit(original.runId(),binding));
        assertEquals(held.egress(),resumed.egress());
    }
    /** A land fix (M4 slice 7a): the item's own branch exists, at the approved head "b"x40, and its pull request targets TEST-main. */
    RunCommand.ExecuteWorkRun landFix(String id) throws Exception {
        return new RunCommand.ExecuteWorkRun(new RunCommand.ExecuteRun(id,new RepoRef("TEST-work","app"),"https://forge.example.test/TEST/app.git","spire/work-TEST","b".repeat(40),
                "spire/work-TEST","TEST task","codex","TEST-model","TEST-image",List.of("TEST-original/**"),60,scm(id,"TEST-original-secret"),null).onExistingBranch("TEST-main"),binding);
    }
    RunCommand.PublishWorkRun existingPermit(String id,String expected,String tip) throws Exception {
        RunCommand.PublishWorkRun plain=permit(id,binding);
        return new RunCommand.PublishWorkRun(id,plain.permit().onExistingBranch(expected,tip),plain.scmCredential());
    }
    @Test void anExistingBranchItemBuildFetchesThePullRequestBase() throws Exception {
        RunUnitSpec unit=builder.builtHeld(landFix("TEST-run"),new CodexAdapter()).unit();
        assertEquals("TEST-main",unit.init().environment().get("SPIRE_FETCH_BRANCH"));
        assertEquals("existing",unit.publisher().environment().get("SPIRE_BRANCH_MODE"));
        assertFalse(unit.agent().environment().containsKey("SPIRE_FETCH_BRANCH"));
    }
    /** A build that starts from a checkpoint tells its held publisher where, to refuse a head off that chain (M4 slice 3, A2). */
    @Test void theHeldPublisherIsToldTheStartHead() throws Exception {
        RunCommand.ExecuteWorkRun plain=command("TEST-run",null);
        RunCommand.ExecuteWorkRun step=new RunCommand.ExecuteWorkRun(plain.execution().fromCheckpoint("TEST-previous","c".repeat(40)),binding);
        RunUnitSpec unit=builder.builtHeld(step,new CodexAdapter()).unit();
        assertEquals("c".repeat(40),unit.publisher().environment().get("SPIRE_START_HEAD"));
        assertFalse(unit.agent().environment().containsKey("SPIRE_START_HEAD"),"the agent is not told");
        assertFalse(builder.builtHeld(plain,new CodexAdapter()).unit().publisher().environment().containsKey("SPIRE_START_HEAD"),"a build from the base has no start head");
        RunUnitSpec fix=builder.builtHeld(new RunCommand.ExecuteWorkRun(landFix("TEST-run").execution().fromCheckpoint("TEST-previous","c".repeat(40)),binding),new CodexAdapter()).unit();
        assertEquals("c".repeat(40),fix.publisher().environment().get("SPIRE_START_HEAD"),"on an existing branch too");
    }
    /** The gate learns that a store is wanted, and nothing about the store: it holds the keys of neither. */
    @Test void aBuildForAStoreTellsItsGateToProveABundle() throws Exception {
        RunCommand.ExecuteWorkRun disk=command("TEST-run",null);
        RunUnitSpec unit=builder.builtHeld(disk.withStore(new dev.codespire.contract.store.SealedBuildStore(FakeStoredBuilds.STORE,1,"TEST-ciphertext")),new CodexAdapter()).unit();
        assertEquals("1",unit.publisher().environment().get("SPIRE_STORE_WANTED"));
        assertFalse(unit.publisher().environment().containsValue("TEST-ciphertext"));
        assertFalse(unit.agent().environment().containsKey("SPIRE_STORE_WANTED"),"the agent is not told");
        assertFalse(builder.builtHeld(disk,new CodexAdapter()).unit().publisher().environment().containsKey("SPIRE_STORE_WANTED"));
    }
    /** The unit is stored for days and the permitted publisher starts days later: a link that writes the object is in neither. */
    @Test void noStoredUnitAndNoPermittedPublisherHoldsTheLinkOrTheKey() throws Exception {
        RunCommand.ExecuteWorkRun original=command("TEST-run",null).withStore(new dev.codespire.contract.store.SealedBuildStore(FakeStoredBuilds.STORE,1,"TEST-ciphertext"));
        RunUnitSpec held=builder.builtHeld(original,new CodexAdapter()).unit();
        RunUnitSpec permitted=successors.publication(held,original,permit(original.runId(),binding));
        for (RunUnitSpec unit:List.of(held,permitted)) {
            for (dev.codespire.runtime.ContainerSpec container:List.of(unit.init(),unit.agent(),unit.publisher())) {
                assertFalse(container.environment().containsKey("SPIRE_STORE_PUT_URL"));
                assertFalse(container.environment().containsKey("SPIRE_STORE_KEY"));
            }
        }
    }
    /** The permitted publisher gets an environment made for it. Nothing that a gate was given is passed on. */
    @Test void thePermittedPublisherGetsNothingThatTheGateWasGiven() throws Exception {
        RunCommand.ExecuteWorkRun original=command("TEST-run",null).withStore(new dev.codespire.contract.store.SealedBuildStore(FakeStoredBuilds.STORE,1,"TEST-ciphertext"));
        RunUnitSpec held=builder.builtHeld(original,new CodexAdapter()).unit();
        Map<String,String> given=new HashMap<>(held.publisher().environment());
        given.put("SPIRE_STORE_PUT_URL","https://store.example.test/TEST-object?TEST-signature");
        given.put("SPIRE_STORE_KEY","TEST-data-key");
        dev.codespire.runtime.ContainerSpec gate=new dev.codespire.runtime.ContainerSpec(held.publisher().image(),held.publisher().argv(),given,held.publisher().mounts());
        Map<String,String> permitted=successors.publication(held.withPublisher(gate),original,permit(original.runId(),binding)).publisher().environment();
        for (String name:List.of("SPIRE_STORE_PUT_URL","SPIRE_STORE_KEY","SPIRE_STORE_WANTED")) {
            assertTrue(given.containsKey(name),name);
            assertFalse(permitted.containsKey(name),name);
        }
        assertFalse(permitted.containsValue(given.get("SPIRE_STORE_PUT_URL")));
        assertFalse(permitted.containsValue("TEST-data-key"));
    }
    /** Only a plan step may finish empty (M4 slice 3, decision 14): its held publisher alone is told so. */
    @Test void onlyAnEmptyAllowedRunTellsThePublisher() throws Exception {
        RunUnitSpec step=builder.builtHeld(command("TEST-run",null).allowingEmpty(),new CodexAdapter()).unit();
        assertEquals("1",step.publisher().environment().get("SPIRE_EMPTY_ALLOWED"));
        assertFalse(step.agent().environment().containsKey("SPIRE_EMPTY_ALLOWED"),"the agent is not told");
        assertFalse(builder.builtHeld(command("TEST-run",null),new CodexAdapter()).unit().publisher().environment().containsKey("SPIRE_EMPTY_ALLOWED"),
                "an ordinary held build keeps today's missing-checkpoint failure");
        assertFalse(builder.builtHeld(landFix("TEST-run"),new CodexAdapter()).unit().publisher().environment().containsKey("SPIRE_EMPTY_ALLOWED"),
                "a land fix is never empty");
    }
    @Test void aNewBranchItemBuildFetchesNothingExtra() throws Exception {
        RunUnitSpec unit=builder.builtHeld(command("TEST-run",null),new CodexAdapter()).unit();
        assertFalse(unit.init().environment().containsKey("SPIRE_FETCH_BRANCH"));
    }
    @Test void anExpectedHeadPermitNeedsAnExistingBranchRunFromThatHead() throws Exception {
        RunCommand.ExecuteWorkRun original=landFix("TEST-run");RunUnitSpec held=builder.builtHeld(original,new CodexAdapter()).unit();
        RunCommand.PublishWorkRun otherHead=existingPermit(original.runId(),"d".repeat(40),null);
        assertThrows(IllegalArgumentException.class,()->successors.publication(held,original,otherHead));
        RunCommand.ExecuteWorkRun merging=original.withMergedBaseTip("e".repeat(40));RunUnitSpec heldMerging=builder.builtHeld(merging,new CodexAdapter()).unit();
        RunUnitSpec resumed=successors.publication(heldMerging,merging,existingPermit(original.runId(),"b".repeat(40),"e".repeat(40)));
        assertFalse(resumed.publisher().environment().containsKey("SPIRE_REVIEW_FIX"));
        var land = existingPermit(original.runId(),"b".repeat(40),"e".repeat(40));
        var review = new RunCommand.PublishWorkRun(land.runId(), land.permit().forReviewFix(), land.scmCredential());
        var previous = java.util.UUID.randomUUID();
        var retry = new RunCommand.PublishWorkRun(land.runId(), review.permit().afterParking(previous), land.scmCredential());
        var env = successors.publication(heldMerging, merging, retry).publisher().environment();
        assertEquals(previous.toString(), env.get("SPIRE_PARKED_ATTEMPT"));
        assertEquals("1", env.get("SPIRE_REVIEW_FIX"));
        assertEquals(land.permit().head(), env.get("SPIRE_PERMITTED_HEAD"));
        assertEquals(land.permit().mergedBaseTip(), env.get("SPIRE_MERGED_BASE_TIP"));
        assertEquals("1", successors.publication(heldMerging, merging, review).publisher().environment().get("SPIRE_REVIEW_FIX"));
        assertEquals("b".repeat(40),resumed.publisher().environment().get("SPIRE_EXPECTED_REMOTE_HEAD"));
        assertEquals("e".repeat(40),resumed.publisher().environment().get("SPIRE_MERGED_BASE_TIP"));
        RunUnitSpec noTip=successors.publication(held,original,existingPermit(original.runId(),"b".repeat(40),null));
        assertFalse(noTip.publisher().environment().containsKey("SPIRE_MERGED_BASE_TIP"));
        RunCommand.ExecuteWorkRun fresh=command("TEST-run",null);RunUnitSpec freshHeld=builder.builtHeld(fresh,new CodexAdapter()).unit();
        RunCommand.PublishWorkRun onANewBranch=existingPermit(fresh.runId(),"b".repeat(40),null);
        assertThrows(IllegalArgumentException.class,()->successors.publication(freshHeld,fresh,onANewBranch),"a new branch has no remote head to expect");
        assertFalse(successors.publication(freshHeld,fresh,permit(fresh.runId(),binding)).publisher().environment().containsKey("SPIRE_EXPECTED_REMOTE_HEAD"));
    }
    /** The held build gates the base merge first: its publisher must excuse the same base tip the permit will. */
    @Test void aLandFixsHeldPublisherReceivesTheBaseTip() throws Exception {
        RunUnitSpec merging=builder.builtHeld(landFix("TEST-run").withMergedBaseTip("e".repeat(40)),new CodexAdapter()).unit();
        assertEquals("e".repeat(40),merging.publisher().environment().get("SPIRE_MERGED_BASE_TIP"));
        assertEquals(List.of("spire-publish-held"),merging.publisher().argv());
        assertEquals("e".repeat(40),merging.init().environment().get("SPIRE_MERGED_BASE_TIP"),"init merges the commit the gate excuses");
        assertFalse(merging.agent().environment().containsKey("SPIRE_MERGED_BASE_TIP"));
        RunUnitSpec failedChecks=builder.builtHeld(landFix("TEST-run"),new CodexAdapter()).unit();
        assertFalse(failedChecks.publisher().environment().containsKey("SPIRE_MERGED_BASE_TIP"));
        assertFalse(failedChecks.init().environment().containsKey("SPIRE_MERGED_BASE_TIP"));
    }
    @Test void aPermitMustExcuseTheSameBaseTipAsTheHeldBuild() throws Exception {
        RunCommand.ExecuteWorkRun merging=landFix("TEST-run").withMergedBaseTip("e".repeat(40));RunUnitSpec held=builder.builtHeld(merging,new CodexAdapter()).unit();
        RunCommand.PublishWorkRun otherTip=existingPermit(merging.runId(),"b".repeat(40),"f".repeat(40));
        assertThrows(IllegalArgumentException.class,()->successors.publication(held,merging,otherTip));
        RunCommand.PublishWorkRun noTip=existingPermit(merging.runId(),"b".repeat(40),null);
        assertThrows(IllegalArgumentException.class,()->successors.publication(held,merging,noTip),"the checkpoint was gated with the tip");
        RunCommand.ExecuteWorkRun failedChecks=landFix("TEST-run");RunUnitSpec heldChecks=builder.builtHeld(failedChecks,new CodexAdapter()).unit();
        RunCommand.PublishWorkRun widened=existingPermit(failedChecks.runId(),"b".repeat(40),"e".repeat(40));
        assertThrows(IllegalArgumentException.class,()->successors.publication(heldChecks,failedChecks,widened),"a permit cannot widen the held build's gate");
    }
    @Test void anExistingBranchRunNeedsAnExpectedHead() throws Exception {
        RunCommand.ExecuteWorkRun original=landFix("TEST-run");RunUnitSpec held=builder.builtHeld(original,new CodexAdapter()).unit();
        RunCommand.PublishWorkRun plain=permit(original.runId(),binding);
        assertThrows(IllegalArgumentException.class,()->successors.publication(held,original,plain));
    }
}
