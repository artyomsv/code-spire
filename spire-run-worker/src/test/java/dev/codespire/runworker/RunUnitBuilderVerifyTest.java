package dev.codespire.runworker;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.MachineAccountCredential;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.work.AgentInternet;
import dev.codespire.contract.work.WorkRunBinding;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.harness.codex.CodexAdapter;
import dev.codespire.runtime.CheckInternet;
import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.UnitRefusedException;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class RunUnitBuilderVerifyTest {
    final ObjectMapper mapper = new ObjectMapper();
    final EncryptionService encryption = new EncryptionService(EncryptionService.generateKeysetBase64());
    final WorkRunBinding binding = new WorkRunBinding("TEST-work", 1, UUID.randomUUID(), "a".repeat(64));
    final RunUnitBuilder builder = new RunUnitBuilder();
    final HeldUnitSuccessors successors = new HeldUnitSuccessors();
    final UUID attempt = UUID.randomUUID();
    final String head = "c".repeat(40);

    RunUnitBuilderVerifyTest() {
        builder.credentials = new Credentials();
        builder.credentials.encryption = encryption;
        builder.credentials.mapper = mapper;
        builder.enterprise = RunLauncherTest.noCorporateEnvironment();
        builder.publisherImage = "TEST-publisher";
        builder.maxWallClockSeconds = 1800;
        builder.egressMode = dev.codespire.runtime.EgressPolicy.Mode.OFF;
        builder.runtime = new RunLauncherTest.FakeRuntime();
        successors.credentials = builder.credentials;
        successors.enterprise = builder.enterprise;
        successors.publisherImage = builder.publisherImage;
        successors.maxWallClockSeconds = builder.maxWallClockSeconds;
        successors.reads = new FakeStoredReads();
    }

    String scm(String id) throws Exception {
        return encryption.encryptString(mapper.writeValueAsString(new MachineAccountCredential("TEST-bot", "TEST-read-secret")), RunCommand.scmCredentialAad(id));
    }
    RunCommand.ExecuteRun execution(String id) throws Exception {
        return new RunCommand.ExecuteRun(id, new RepoRef("TEST-work", "app"), "https://forge.example.test/TEST/app.git", "main", "b".repeat(40),
                "spire/TEST-build", "TEST task", "codex", "TEST-model", "TEST-agent-image", List.of(), 60, scm(id), null);
    }
    RunCommand.ExecuteWorkRun held() throws Exception { return new RunCommand.ExecuteWorkRun(execution("TEST-run"), binding); }
    RunCommand.VerifyWork verify(long timeout, String... commands) {
        return new RunCommand.VerifyWork("TEST-run", binding, attempt, head, List.of(commands), timeout);
    }

    @Test void prepareRebuildsTheCheckpointWithTheReadCredential() throws Exception {
        var unit = successors.verifyUnit(held(), verify(600, "make test"));
        ContainerSpec prepare = unit.prepare();
        assertEquals("TEST-publisher", prepare.image());
        assertEquals(List.of("spire-verify-prepare"), prepare.argv());
        assertEquals(head, prepare.environment().get("SPIRE_CHECKPOINT_HEAD"));
        assertEquals("TEST-read-secret", prepare.environment().get("SPIRE_CLONE_SECRET"));
        assertEquals("/handoff", prepare.environment().get("SPIRE_HANDOFF_DIR"));
        assertEquals(List.of(Mount.readOnly("handoff", "/handoff"), Mount.writable("verify-" + attempt, "/workspace")), prepare.mounts());
        assertEquals(Duration.ofSeconds(600), unit.timeout());
    }

    @Test void eachCheckRunsTheCommandInTheAgentImageWithNoCredential() throws Exception {
        var unit = successors.verifyUnit(held(), verify(600, "./gradlew check", "npm test"));
        assertEquals(2, unit.checks().size());
        ContainerSpec check = unit.checks().getFirst();
        assertEquals("TEST-agent-image", check.image());
        assertEquals(List.of("/bin/sh", "-c"), check.entrypoint());
        assertEquals(List.of("./gradlew check"), check.argv());
        assertEquals(java.util.Map.of(), check.environment());
        assertEquals(List.of(Mount.writable("verify-" + attempt, "/workspace")), check.mounts());
    }

    /** The login is for the pull alone: what a check can read has nothing of it. */
    @Test void eachCheckRunsInItsOwnImageAndNoContainerHasTheLogin() throws Exception {
        var login = new dev.codespire.runtime.ImagePull(new dev.codespire.runtime.RegistryCredential("registry.invalid", "TEST-robot", "TEST-registry-secret"),
                java.util.Set.of("TEST-jdk-image", "TEST-node-image"));
        var unit = successors.verifyUnit(held(), verify(600, "mvn verify", "npm test"),
                new CheckImages.Resolved(List.of("TEST-jdk-image", "TEST-node-image"), login));
        assertEquals(List.of("TEST-jdk-image", "TEST-node-image"), unit.checks().stream().map(ContainerSpec::image).toList());
        assertEquals(List.of("npm test"), unit.checks().getLast().argv());
        assertEquals(login, unit.pull());
        assertEquals("TEST-publisher", unit.prepare().image());
        assertTrue(unit.checks().stream().allMatch(check -> check.environment().isEmpty()));
        assertFalse(unit.prepare().environment().containsValue("TEST-registry-secret"));
    }

    @Test void aCheckWithToolsGetsNoUnitWithoutItsImage() {
        var tools = verify(600, "make").withImages(List.of(CheckImagesCase.JDK));
        assertThrows(IllegalArgumentException.class, () -> successors.verifyUnit(held(), tools));
    }

    RunCommand.ExecuteWorkRun heldWith(AgentInternet setting) throws Exception {
        return new RunCommand.ExecuteWorkRun(execution("TEST-run").withAgentInternet(setting), binding);
    }

    @Test void aBuildWithNoSettingLeavesItsChecksAsInstalled() throws Exception {
        assertEquals(CheckInternet.AS_INSTALLED, successors.verifyUnit(held(), verify(600, "make")).internet());
    }

    /** Read from the build's own setting: its unit carries no web proxy for "off", so nothing could be copied from it. */
    @Test void aBuildWhoseSettingIsOffHasClosedChecks() throws Exception {
        RunCommand.ExecuteWorkRun off = heldWith(new AgentInternet(AgentInternet.Mode.OFF, List.of()));
        assertEquals(CheckInternet.CLOSED, successors.verifyUnit(off, verify(600, "make")).internet());
    }

    @Test void aListOfHostsIsEnforcedForTheChecksAndOpenIsReported() throws Exception {
        successors.egressMode = EgressPolicy.Mode.REPORT;
        RunCommand.ExecuteWorkRun listed = heldWith(new AgentInternet(AgentInternet.Mode.HOSTS, List.of("registry.example.test")));
        RunCommand.ExecuteWorkRun open = heldWith(new AgentInternet(AgentInternet.Mode.OPEN, List.of()));

        assertEquals(CheckInternet.through(new EgressPolicy(EgressPolicy.Mode.ENFORCE, Set.of("registry.example.test"))),
                successors.verifyUnit(listed, verify(600, "make")).internet());
        assertEquals(CheckInternet.through(new EgressPolicy(EgressPolicy.Mode.REPORT, Set.of())),
                successors.verifyUnit(open, verify(600, "make")).internet());
    }

    /** With the egress proxy switched off there is nothing to filter a list with. Closed checks need no proxy. */
    @Test void checksThatNeedAProxyAreRefusedWhereTheDeploymentHasNone() throws Exception {
        successors.egressMode = EgressPolicy.Mode.OFF;
        RunCommand.ExecuteWorkRun listed = heldWith(new AgentInternet(AgentInternet.Mode.HOSTS, List.of("registry.example.test")));
        RunCommand.ExecuteWorkRun off = heldWith(new AgentInternet(AgentInternet.Mode.OFF, List.of()));

        UnitRefusedException refused = assertThrows(UnitRefusedException.class,
                () -> successors.verifyUnit(listed, verify(600, "make")));

        assertEquals("agent_internet_needs_egress_proxy", refused.detail());
        assertEquals(CheckInternet.CLOSED, successors.verifyUnit(off, verify(600, "make")).internet());
    }

    @Test void aTimeLimitOverTheWorkersMaximumIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> successors.verifyUnit(held(), verify(1801, "make")));
    }

    /** An older worker drops the images and the real limit, so this rule and this number are all that it has. */
    @Test void theRuleOfAnOlderWorkerRefusesTheNumberThatIsSent() {
        long sent = verify(60, "make").withImages(List.of(CheckImagesCase.JDK)).forImageMakers().timeoutSeconds();

        assertTrue(HeldUnitSuccessors.isOverMaximum(sent, Long.MAX_VALUE - 1));
    }

    /** As it is read back from a row that an older worker stored. This version has no maximum that allows it. */
    @Test void aCheckWithNoRealLimitIsRefusedAtEveryMaximum() {
        successors.maxWallClockSeconds = Long.MAX_VALUE;

        assertThrows(IllegalArgumentException.class, () -> successors.verifyUnit(held(), verify(Long.MAX_VALUE, "make")));
    }

    @Test void aCheckWithToolsHasItsRealLimit() throws Exception {
        List<Duration> asked = new java.util.ArrayList<>();
        successors.reads = new FakeStoredReads() {
            @Override java.util.Optional<java.util.Map<String, String>> forCheck(String heldRunId, Duration limit) {
                asked.add(limit);
                return super.forCheck(heldRunId, limit);
            }
        };
        var tools = verify(600, "make").withImages(List.of(CheckImagesCase.JDK)).forImageMakers();

        var unit = successors.verifyUnit(held(), tools, new CheckImages.Resolved(List.of("TEST-jdk-image"), null));

        assertEquals(Duration.ofSeconds(600), unit.timeout());
        assertEquals(List.of(Duration.ofSeconds(600)), asked, "a link of a build store lives for it");
    }

    @Test void aVerifyOfAnotherBuildIsRefused() {
        var other = new RunCommand.VerifyWork("TEST-run", new WorkRunBinding("TEST-other", 1, UUID.randomUUID(), "a".repeat(64)), attempt, head, List.of("make"), 60);
        assertThrows(IllegalArgumentException.class, () -> successors.verifyUnit(held(), other));
    }

    @Test void aRetriedBuildsInitReadsThePreviousRunsHandoffReadOnly() throws Exception {
        var retried = new RunCommand.ExecuteWorkRun(execution("TEST-retry").fromCheckpoint("TEST-previous", head), binding);
        var init = builder.builtHeld(retried, new CodexAdapter()).unit().init();
        assertTrue(init.mounts().contains(Mount.ofRun("TEST-previous", "handoff", "/checkpoint")));
        assertEquals(head, init.environment().get("SPIRE_CHECKPOINT_HEAD"));
        assertEquals("/checkpoint", init.environment().get("SPIRE_CHECKPOINT_DIR"));
    }

    @Test void aFirstBuildsInitHasNoCheckpoint() throws Exception {
        var init = builder.builtHeld(held(), new CodexAdapter()).unit().init();
        assertEquals(List.of(Mount.writable("workspace", "/workspace")), init.mounts());
        assertNull(init.environment().get("SPIRE_CHECKPOINT_HEAD"));
    }
}
