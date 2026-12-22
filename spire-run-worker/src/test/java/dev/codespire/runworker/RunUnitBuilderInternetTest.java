package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.work.AgentInternet;
import dev.codespire.contract.work.WorkRunBinding;
import dev.codespire.harness.codex.CodexAdapter;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.ModelProxyReport;
import dev.codespire.runtime.RunRuntime;
import dev.codespire.runtime.RunUnitSpec;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static dev.codespire.runtime.EgressPolicy.Mode.ENFORCE;
import static dev.codespire.runtime.EgressPolicy.Mode.REPORT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a repository's internet setting makes of a unit, where the agent holds the credential and where a proxy does. */
class RunUnitBuilderInternetTest extends ModelProxyUnitFixture {

    private static final String REGISTRY = "registry.example.test";

    private static final AgentInternet OFF = new AgentInternet(AgentInternet.Mode.OFF, List.of());

    private static final AgentInternet LISTED = new AgentInternet(AgentInternet.Mode.HOSTS, List.of(REGISTRY));

    private static final AgentInternet OPEN = new AgentInternet(AgentInternet.Mode.OPEN, List.of());

    private RunCommand.ExecuteRun command(AgentInternet setting) {
        return new RunCommand.ExecuteRun(RUN_ID, new RepoRef("acme", "app"), "https://github.com/acme/app.git",
                "main", "abc1234", "spire/run_1", "TEST-fix", "codex", "gpt-5.6", "spire-agent-codex:1", List.of(), 3600,
                packedScm(SCM_LOGIN, SCM_TOKEN),
                encryption.encryptString(HARNESS_KEY, RunCommand.harnessCredentialAad(RUN_ID))).withAgentInternet(setting);
    }

    private BuiltUnit built(CredentialProxyMode proxy, AgentInternet setting) {
        return proxying(proxy, REPORT).builtRun(command(setting), new CodexAdapter());
    }

    /** A seat's build, the only one whose agent may hold its credential. */
    private BuiltUnit unproxied(AgentInternet setting) {
        return proxying(CredentialProxyMode.REVIEWS, REPORT).builtRun(command(setting).paidBySignIn(), new CodexAdapter());
    }

    private EgressPolicy direct(AgentInternet setting) {
        RunUnitSpec unit = unproxied(setting).unit();
        assertNull(unit.modelProxy(), "guards the guard: this agent holds its credential");
        assertNull(unit.web());
        return unit.egress();
    }

    @Test
    void anAgentThatHoldsItsCredentialGetsTheSettingOnItsOneProxy() {
        EgressPolicy installed = direct(null);
        assertEquals(REPORT, installed.mode(), "as installed");

        assertEquals(new EgressPolicy(ENFORCE, installed.hosts()), direct(OFF));
        Set<String> both = new HashSet<>(installed.hosts());
        both.add(REGISTRY);
        assertEquals(new EgressPolicy(ENFORCE, both), direct(LISTED));
        assertEquals(installed, direct(OPEN));
    }

    @Test
    void besideAModelProxyTheSettingIsAWebProxyAndTheModelsListStays() {
        RunUnitSpec installed = built(CredentialProxyMode.ALL, null).unit();

        assertNull(installed.web());
        assertNull(built(CredentialProxyMode.ALL, OFF).unit().web());
        RunUnitSpec listed = built(CredentialProxyMode.ALL, LISTED).unit();
        assertEquals(new EgressPolicy(ENFORCE, Set.of(REGISTRY)), listed.web());
        assertEquals(installed.egress(), listed.egress());
        assertEquals(new EgressPolicy(REPORT, Set.of()), built(CredentialProxyMode.ALL, OPEN).unit().web());
    }

    /** Answers as the Docker arm does (DockerRunRuntimeTest). */
    private static final RunRuntime DOCKER = dockerArm();

    /** The port's own default, which is what the Kubernetes arm answers (ArmBoundaryTest). */
    private static final RunRuntime KUBERNETES = new RunLauncherTest.FakeRuntime();

    private static RunRuntime dockerArm() {
        RunLauncherTest.FakeRuntime docker = new RunLauncherTest.FakeRuntime();
        docker.keepsInstalledInternet = true;
        return docker;
    }

    /** A builder whose units keep the credential in a model proxy, on that arm. */
    private RunUnitBuilder on(RunRuntime runtime, EgressPolicy.Mode egress) {
        RunUnitBuilder builder = proxying(CredentialProxyMode.ALL, egress);
        builder.runtime = runtime;
        return builder;
    }

    private EgressPolicy webOfABuild(RunRuntime runtime, EgressPolicy.Mode egress, AgentInternet setting) {
        RunUnitSpec unit = on(runtime, egress).builtRun(command(setting), new CodexAdapter()).unit();
        assertNotNull(unit.modelProxy(), "guards the guard: a model proxy holds the credential");
        return unit.web();
    }

    /** A Docker build could download packages before its credential left the agent, and must still. */
    @Test
    void aDockerBuildWithNoSettingKeepsTheInternetItHad() {
        assertEquals(new EgressPolicy(REPORT, Set.of()), webOfABuild(DOCKER, REPORT, null));
        assertNull(webOfABuild(DOCKER, ENFORCE, null), "an enforcing deployment never opened more than the model");
        assertNull(webOfABuild(KUBERNETES, REPORT, null), "a build there never had any");
    }

    /** With no model proxy its one egress proxy is still the agent's way to the internet, so a second adds nothing. */
    @Test
    void aSeatsDockerBuildWithNoModelProxyGetsNoWebProxy() {
        RunUnitBuilder builder = proxying(CredentialProxyMode.REVIEWS, REPORT);
        builder.runtime = DOCKER;

        RunUnitSpec unit = builder.builtRun(command(null).paidBySignIn(), new CodexAdapter()).unit();

        assertNull(unit.modelProxy());
        assertNull(unit.web());
        assertEquals(REPORT, unit.egress().mode());
    }

    /** A work item's build downloads packages too, and its unit is built on a path of its own. */
    @Test
    void aHeldDockerBuildWithNoSettingKeepsTheInternetItHad() {
        RunCommand.ExecuteWorkRun held = new RunCommand.ExecuteWorkRun(command(null),
                new WorkRunBinding("TEST-item", 1, new UUID(0, 1), "a".repeat(64)));

        RunUnitSpec unit = on(DOCKER, REPORT).builtHeld(held, new CodexAdapter()).unit();

        assertNotNull(unit.modelProxy(), "guards the guard: a model proxy holds the credential");
        assertEquals(new EgressPolicy(REPORT, Set.of()), unit.web());
    }

    @Test
    void onDockerASettingStillDecides() {
        assertNull(webOfABuild(DOCKER, REPORT, OFF));
        assertEquals(new EgressPolicy(ENFORCE, Set.of(REGISTRY)), webOfABuild(DOCKER, REPORT, LISTED));
        assertEquals(new EgressPolicy(REPORT, Set.of()), webOfABuild(DOCKER, ENFORCE, OPEN));
    }

    @Test
    void aDockerReviewAndADraftKeepNoInternet() {
        RunUnitBuilder docker = on(DOCKER, REPORT);

        RunUnitSpec review = docker.builtReview(review(reviewExecution(HARNESS_KEY)), new CodexAdapter()).unit();
        RunUnitSpec draft = docker.builtReadOnly(draft(draftCommand(null)), new CodexAdapter()).unit();

        assertNotNull(review.modelProxy(), "guards the guard");
        assertNotNull(draft.modelProxy(), "guards the guard");
        assertNull(review.web());
        assertNull(draft.web());
    }

    /** A review may hold a stranger's code: a mistake in the orchestrator must not open one. */
    @Test
    void aReviewASpecificationAndAPlanIgnoreIt() {
        for (CredentialProxyMode mode : List.of(CredentialProxyMode.REVIEWS, CredentialProxyMode.ALL)) {
            RunUnitBuilder builder = proxying(mode, REPORT);
            RunUnitSpec plain = builder.builtReadOnly(draft(draftCommand(null)), new CodexAdapter()).unit();
            RunUnitSpec asked = builder.builtReadOnly(draft(draftCommand(OPEN)), new CodexAdapter()).unit();
            assertEquals(plain.egress(), asked.egress(), mode.name());
            assertNull(asked.web(), mode.name());

            RunUnitSpec review = builder.builtReview(review(reviewExecution(HARNESS_KEY).withAgentInternet(OPEN)),
                    new CodexAdapter()).unit();
            assertNull(review.web(), mode.name());
            assertEquals(REPORT, review.egress().mode(), mode.name());
        }
    }

    /** Paid by a seat, which every mode accepts: mode REVIEWS leaves a draft unproxied. */
    private RunCommand.ExecuteRun draftCommand(AgentInternet setting) {
        return new RunCommand.ExecuteRun(RUN_ID, new RepoRef("acme", "app"), "https://github.com/acme/app.git",
                "main", "abc1234", DRAFT_BRANCH, "TEST-write", "codex", "gpt-5.6", "spire-agent-codex:1", List.of(), 3600,
                packedScm(SCM_LOGIN, SCM_TOKEN),
                encryption.encryptString(seatFile(), RunCommand.harnessCredentialAad(RUN_ID)))
                .paidBySignIn().withAgentInternet(setting);
    }

    /** With the kill switch on there is no proxy, so a setting could only be ignored. */
    @Test
    void withoutAnEgressProxyASettingIsRefusedByName() {
        for (AgentInternet setting : List.of(OFF, LISTED, OPEN)) {
            IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                    () -> proxying(CredentialProxyMode.REVIEWS, EgressPolicy.Mode.OFF)
                            .builtRun(command(setting).paidBySignIn(), new CodexAdapter()));
            assertEquals("agent_internet_needs_egress_proxy", refused.getMessage());
        }
    }

    private static RunResult.EgressAttempt refused(String host, String source) {
        return new RunResult.EgressAttempt(host, 443, false, false, source);
    }

    /** One proxy serves both here, so what the harness does not declare was asked for under the setting. */
    @Test
    void onOneProxyAHostTheHarnessDoesNotDeclareIsTheSettings() {
        String model = unproxied(null).unit().egress().hosts().iterator().next();
        SidecarRecords seen = new SidecarRecords(List.of(refused(model, "model"), refused("other.example.test", "model")),
                ModelProxyReport.NONE);

        List<RunResult.EgressAttempt> under = unproxied(LISTED).sourced(seen).egress();

        assertEquals(List.of(refused(model, "model"), refused("other.example.test", "web")), under);
        assertEquals(List.of(model), EgressResults.refusedHosts(under), "only the harness's own host explains a failure");
        assertEquals(seen, unproxied(null).sourced(seen));
        assertEquals(seen, built(CredentialProxyMode.ALL, LISTED).sourced(seen));
        assertTrue(EgressResults.refusedHosts(seen.egress()).contains("other.example.test"), "with no setting it does");
    }
}
