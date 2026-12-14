package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunReviewArtifact;
import dev.codespire.harness.HarnessAdapter;
import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.ImageDescription;
import dev.codespire.runtime.RunRuntime;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.k8s.KindRuntime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * M5-AC-25: a harness the Kubernetes arm has never seen ({@link TestHarnessAdapter}) runs as a review unit on a real
 * cluster, through the real launcher and the real unit builder. Only the clone is a stand-in, so no forge is needed.
 */
@Tag("kind")
class NewHarnessOnKindIT {

    private static final String UNIT_IMAGE = "spire-test-unit:TEST";

    private static final String MODEL_PROXY_IMAGE = "spire-model-proxy:TEST";

    /** Logs one 401 on {@link TestHarnessAdapter#MODEL_CALL}, in the model proxy's own format. */
    private static final String REFUSED_KEY_IMAGE = "spire-test-model-stub:TEST";

    private final ModelProxyUnitFixture fixture = new ModelProxyUnitFixture() { };

    private String namespace;

    @BeforeEach
    void createTheNamespace() {
        namespace = KindRuntime.newNamespace("test-harness");
    }

    @AfterEach
    void removeTheNamespace() {
        KindRuntime.deleteNamespace(namespace);
    }

    @Test
    void aHarnessTheArmHasNeverSeenRunsAsAUnit() {
        RunResult result = launch(TestHarnessAdapter.answering("TEST-answer"), MODEL_PROXY_IMAGE);

        RunReviewArtifact artifact = assertInstanceOf(RunReviewArtifact.class, result, result.toString());
        assertEquals("TEST-answer", artifact.text().strip());
    }

    @Test
    void itsRefusedKeyIsReadFromThePathItDeclared() {
        RunResult result = launch(TestHarnessAdapter.failing(), REFUSED_KEY_IMAGE);

        RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class, result, result.toString());
        assertEquals(RunFailureCause.CREDENTIAL_REJECTED.name(), failed.cause(), failed.detail());
    }

    @Test
    void aFourOhOneOnAPathItDidNotDeclareIsNotARefusedKey() {
        RunResult result = launch(TestHarnessAdapter.failing().declaring("/TEST/other"), REFUSED_KEY_IMAGE);

        RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class, result, result.toString());
        assertNotEquals(RunFailureCause.CREDENTIAL_REJECTED.name(), failed.cause(), failed.detail());
        assertNotEquals(RunFailureCause.RUNTIME_UNAVAILABLE.name(), failed.cause(), "the unit ran: " + failed.detail());
    }

    private RunResult launch(TestHarnessAdapter harness, String modelProxyImage) {
        RunLauncher launcher = RunLauncherTest.launcher(new RunLauncherTest.FakeRuntime(), harness);
        launcher.runtime = holdingItsImages(KindRuntime.in(namespace));
        launcher.builder = withoutAForge(modelProxyImage);
        return launcher.launchReview(ModelProxyUnitFixture.review(execution()), RunObserver.IGNORING);
    }

    /** The fixture's review, on the test unit image and a forge that does not exist. */
    private RunCommand.ExecuteRun execution() {
        RunCommand.ExecuteRun base = fixture.reviewExecution(ModelProxyUnitFixture.HARNESS_KEY);
        return new RunCommand.ExecuteRun(base.runId(), base.repo(), "https://test-forge.example/TEST-owner/app.git",
                base.baseBranch(), base.baseCommit(), base.branch(), base.prompt(), "TEST-harness", "TEST-model",
                UNIT_IMAGE, base.protectedPaths(), 300, base.scmCredential(), base.harnessCredential(), false,
                base.protectedBranch());
    }

    /** The real builder's unit, with a shell in place of the clone. */
    private RunUnitBuilder withoutAForge(String modelProxyImage) {
        RunUnitBuilder real = fixture.proxying(CredentialProxyMode.REVIEWS, EgressPolicy.Mode.ENFORCE);
        real.modelProxyImage = modelProxyImage;
        return new RunUnitBuilder() {
            @Override
            BuiltUnit builtReview(RunCommand.ExecuteReviewRun review, HarnessAdapter adapter) {
                return real.builtReview(review, adapter).shaped(unit -> unit.withInit(closingTheFetch(unit.init())));
            }
        };
    }

    /** Asks the fetch proxy to close, as the real clone does as its last act; the unit does not start without it. */
    private static ContainerSpec closingTheFetch(ContainerSpec init) {
        String close = "nc -w 2 " + RunUnitSpec.FETCH_PROXY_ALIAS + " " + RunUnitSpec.FETCH_CLOSE_PORT + " </dev/null";
        return new ContainerSpec(UNIT_IMAGE, List.of(close), init.environment(), init.mounts(), List.of("/bin/sh", "-c"));
    }

    /** The test images are loaded into the node and are in no registry, so the launcher's image question is answered here. */
    private static RunRuntime holdingItsImages(RunRuntime arm) {
        return (RunRuntime) Proxy.newProxyInstance(NewHarnessOnKindIT.class.getClassLoader(),
                new Class<?>[] {RunRuntime.class}, (proxy, method, arguments) -> answer(arm, method, arguments));
    }

    /** Answers the image question itself and passes every other call to the arm, with the arm's own exception. */
    private static Object answer(RunRuntime arm, Method method, Object[] arguments) throws Throwable {
        if (method.getName().equals("describeImage")) {
            return new ImageDescription((String) arguments[0], Map.of());
        }
        try {
            return method.invoke(arm, arguments);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }
}
