package dev.codespire.runtime.k8s;

import static dev.codespire.runtime.k8s.MockUnits.ended;
import static dev.codespire.runtime.k8s.MockUnits.started;
import static dev.codespire.runtime.k8s.SignInMocks.spec;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.SignInStartFailed;
import dev.codespire.runtime.SignInStep;
import io.fabric8.kubernetes.api.model.ContainerStatus;
import io.fabric8.kubernetes.api.model.ContainerStatusBuilder;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The steps a sign-in start reads from its pod, and how a failure the start owns is named. */
@EnableKubernetesMockClient(crud = true)
class SignInWatchTest {

    private static final String NODE = "TEST-node";

    KubernetesClient client;

    /** The states a kubelet writes on the way, one read each: every step once, in order. */
    @Test
    void stepsComeInOrderEachOnceFromScriptedPodStates() {
        List<SignInStep> steps = new ArrayList<>();
        SignInSteps reported = new SignInSteps(steps::add);

        reported.report(SignInStep.UNIT_CREATED);
        reported.observe(pod(null, List.of(), List.of()));
        reported.observe(pod(NODE, List.of(), List.of()));
        reported.observe(pod(NODE, List.of(started(SignInPod.SEAL)), List.of(waiting(SignInPod.SIGN_IN))));
        reported.observe(pod(NODE, List.of(started(SignInPod.SEAL)), List.of(waiting(SignInPod.SIGN_IN))));
        reported.observe(pod(NODE, List.of(ended(SignInPod.SEAL, 0), started(SignInPod.COURIER)),
                List.of(waiting(SignInPod.SIGN_IN))));
        reported.observe(pod(NODE, List.of(ended(SignInPod.SEAL, 0), started(SignInPod.COURIER)),
                List.of(started(SignInPod.SIGN_IN))));

        assertEquals(List.of(SignInStep.UNIT_CREATED, SignInStep.PLACED, SignInStep.SEAL_RUNNING,
                SignInStep.SEAL_PASSED, SignInStep.TOOL_STARTING, SignInStep.WAITING_FOR_CODE), steps);
    }

    /** A read that comes late reports what the pod still proves, skips what it cannot, and never goes back. */
    @Test
    void aLateReadSkipsWhatItMissedAndNothingGoesBack() {
        List<SignInStep> steps = new ArrayList<>();
        SignInSteps reported = new SignInSteps(steps::add);

        reported.observe(pod(NODE, List.of(ended(SignInPod.SEAL, 0), started(SignInPod.COURIER)),
                List.of(started(SignInPod.SIGN_IN))));
        reported.observe(pod(NODE, List.of(started(SignInPod.SEAL)), List.of(waiting(SignInPod.SIGN_IN))));
        reported.report(SignInStep.UNIT_CREATED);

        assertEquals(List.of(SignInStep.PLACED, SignInStep.SEAL_PASSED, SignInStep.WAITING_FOR_CODE), steps);
    }

    /** A sink that throws is logged and ignored: the order still advances and the next step is offered. */
    @Test
    void aSinkThatThrowsDoesNotStopTheSteps() {
        List<SignInStep> offered = new ArrayList<>();
        SignInSteps reported = new SignInSteps(step -> {
            offered.add(step);
            throw new IllegalStateException("TEST broker down");
        });

        reported.report(SignInStep.UNIT_CREATED);
        reported.report(SignInStep.UNIT_CREATED);
        reported.report(SignInStep.PLACED);

        assertEquals(List.of(SignInStep.UNIT_CREATED, SignInStep.PLACED), offered);
    }

    /** A seal that failed is not a passed seal. */
    @Test
    void aFailedSealIsNoStep() {
        List<SignInStep> steps = new ArrayList<>();

        new SignInSteps(steps::add).observe(pod(null, List.of(ended(SignInPod.SEAL, 3)), List.of()));

        assertTrue(steps.isEmpty(), steps.toString());
    }

    @Test
    void theWaitReportsTheCommandStartingAndReturns() {
        Pod created = seed("TEST-signin-watch-steps");
        setStatus(created, List.of(ended(SignInPod.SEAL, 0), started(SignInPod.COURIER)),
                List.of(started(SignInPod.SIGN_IN)));
        List<SignInStep> steps = new ArrayList<>();

        watch().awaitSignIn(created, Duration.ofSeconds(10), new SignInSteps(steps::add));

        assertEquals(List.of(SignInStep.SEAL_PASSED, SignInStep.WAITING_FOR_CODE), steps);
    }

    /** ErrImagePull is a fact about this sign-in: an owned failure named image_unavailable, at once. */
    @Test
    void anImageThatCannotBePulledIsAnOwnedFailure() {
        Pod created = seed("TEST-signin-watch-no-image");
        ContainerStatus unpullable = waiting(SignInPod.SIGN_IN, "ErrImagePull");
        setStatus(created, List.of(ended(SignInPod.SEAL, 0), started(SignInPod.COURIER)), List.of(unpullable));
        List<SignInStep> steps = new ArrayList<>();

        SignInStartFailed failed = assertThrows(SignInStartFailed.class,
                () -> watch().awaitSignIn(created, Duration.ofSeconds(10), new SignInSteps(steps::add)));

        assertEquals(SignInStartFailed.IMAGE_UNAVAILABLE, failed.reason());
        assertTrue(failed.getMessage().startsWith(SignInWatch.IMAGE_UNAVAILABLE), failed.getMessage());
    }

    /** A command that never starts spends the start window, by that name. */
    @Test
    void aCommandThatNeverStartsSpendsTheStartWindow() {
        Pod created = seed("TEST-signin-watch-slow");
        setStatus(created, List.of(ended(SignInPod.SEAL, 0), started(SignInPod.COURIER)),
                List.of(waiting(SignInPod.SIGN_IN)));
        List<SignInStep> steps = new ArrayList<>();

        SignInStartFailed failed = assertThrows(SignInStartFailed.class,
                () -> watch().awaitSignIn(created, Duration.ofSeconds(1), new SignInSteps(steps::add)));

        assertEquals(SignInStartFailed.START_WINDOW_SPENT, failed.reason());
        assertEquals(List.of(SignInStep.SEAL_PASSED, SignInStep.TOOL_STARTING), steps);
    }

    private SignInWatch watch() {
        return new SignInWatch(client, SignInMocks.NAMESPACE);
    }

    private Pod seed(String unitId) {
        return client.pods().inNamespace(SignInMocks.NAMESPACE)
                .resource(SignInPod.of(spec(unitId), MockUnits.shortConfig(), "TEST-key")).create();
    }

    private void setStatus(Pod created, List<ContainerStatus> inits, List<ContainerStatus> containers) {
        new MockUnits(client).setStatus(created.getMetadata().getName(),
                new MockUnits.Status("Pending", null, inits, containers));
    }

    private static Pod pod(String node, List<ContainerStatus> inits, List<ContainerStatus> containers) {
        return new PodBuilder().withNewSpec().withNodeName(node).endSpec()
                .withNewStatus().withInitContainerStatuses(inits).withContainerStatuses(containers).endStatus()
                .build();
    }

    private static ContainerStatus waiting(String name) {
        return waiting(name, "PodInitializing");
    }

    private static ContainerStatus waiting(String name, String reason) {
        return new ContainerStatusBuilder().withName(name).withImage("TEST-agent:TEST")
                .withNewState().withNewWaiting().withReason(reason).endWaiting().endState().build();
    }
}
