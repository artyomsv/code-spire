package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunWorkArtifact;
import dev.codespire.harness.HarnessAdapter;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.k8s.KindRuntime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static dev.codespire.runworker.KindLaunchFixture.MODEL_PROXY_IMAGE;
import static dev.codespire.runworker.KindLaunchFixture.UNIT_IMAGE;
import static dev.codespire.runworker.KindLaunchFixture.closingTheFetch;
import static dev.codespire.runworker.KindLaunchFixture.holdingItsImages;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/**
 * A specification run as a unit on a real cluster, through the real launcher and the real unit builder: read-only, with
 * no inputs, its credential in the model proxy. Only the clone is a stand-in, so no forge is needed.
 */
@Tag("kind")
class DraftOnKindIT {

    private final ModelProxyUnitFixture fixture = new ModelProxyUnitFixture() { };

    private String namespace;

    @BeforeEach
    void createTheNamespace() {
        namespace = KindRuntime.newNamespace("test-draft");
    }

    @AfterEach
    void removeTheNamespace() {
        KindRuntime.deleteNamespace(namespace);
    }

    @Test
    void aDraftReturnsItsArtifactFromARealCluster() {
        RunResult result = launch(CredentialProxyMode.ALL, execution());

        RunWorkArtifact artifact = assertInstanceOf(RunWorkArtifact.class, result, result.toString());
        assertEquals("TEST-specification", artifact.text().strip());
    }

    /** A seat's draft passes the builder in mode REVIEWS; the arm says what is missing rather than run it unproxied. */
    @Test
    void anUnproxiedDraftIsRefusedByName() {
        RunResult result = launch(CredentialProxyMode.REVIEWS, execution().paidBySignIn());

        RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class, result, result.toString());
        assertEquals(RunFailureCause.BAD_COMMAND.name(), failed.cause());
        assertEquals("kubernetes_requires_credential_proxy", failed.detail());
    }

    private RunResult launch(CredentialProxyMode mode, RunCommand.ExecuteRun execution) {
        RunLauncher launcher = RunLauncherTest.launcher(new RunLauncherTest.FakeRuntime(),
                TestHarnessAdapter.answering("TEST-specification"));
        launcher.runtime = holdingItsImages(KindRuntime.in(namespace));
        launcher.builder = withoutAForge(mode);
        return launcher.launchReadOnly(ModelProxyUnitFixture.draft(execution), RunObserver.IGNORING);
    }

    private RunCommand.ExecuteRun execution() {
        RunCommand.ExecuteRun base = fixture.reviewExecution(ModelProxyUnitFixture.HARNESS_KEY);
        return new RunCommand.ExecuteRun(base.runId(), base.repo(), KindLaunchFixture.REMOTE_URI, base.baseBranch(),
                base.baseCommit(), ModelProxyUnitFixture.DRAFT_BRANCH, base.prompt(), "TEST-harness", "TEST-model",
                UNIT_IMAGE, base.protectedPaths(), 300, base.scmCredential(), base.harnessCredential(), false,
                base.protectedBranch());
    }

    /** The real builder's unit, with a shell in place of the clone. */
    private RunUnitBuilder withoutAForge(CredentialProxyMode mode) {
        RunUnitBuilder real = fixture.proxying(mode, EgressPolicy.Mode.ENFORCE);
        real.modelProxyImage = MODEL_PROXY_IMAGE;
        return new RunUnitBuilder() {
            @Override
            BuiltUnit builtReadOnly(RunCommand.ExecuteWorkDraftRun draft, HarnessAdapter adapter) {
                return real.builtReadOnly(draft, adapter).shaped(unit -> unit.withInit(closingTheFetch(unit.init())));
            }
        };
    }
}
