package dev.codespire.runtime.k8s;

import static dev.codespire.runtime.k8s.MockUnits.ended;
import static dev.codespire.runtime.k8s.MockUnits.started;

import dev.codespire.runtime.EnterpriseEnvironment;
import dev.codespire.runtime.SignInRuntime;
import dev.codespire.runtime.SignInStep;
import dev.codespire.runtime.SignInUnitSpec;
import io.fabric8.kubernetes.api.model.ContainerStatus;
import io.fabric8.kubernetes.api.model.ContainerStatusBuilder;
import io.fabric8.kubernetes.api.model.OwnerReferenceBuilder;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.api.model.Status;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Sign-in pods on the fabric8 mock API server. No kubelet runs there: a pod is seeded with the arm's own builder, and
 * the test writes the statuses a kubelet would.
 */
final class SignInMocks {

    static final String NAMESPACE = MockUnits.NAMESPACE;

    static final String RESULT_PATH = "/TEST/home/auth.json";

    private final KubernetesClient client;

    SignInMocks(KubernetesClient client) {
        this.client = client;
    }

    static SignInUnitSpec spec(String unitId) {
        return spec(unitId, Duration.ofMinutes(4));
    }

    static SignInUnitSpec spec(String unitId, Duration startWithin) {
        return new SignInUnitSpec(unitId, "TEST-agent:TEST", List.of("test-login"), RESULT_PATH,
                EnterpriseEnvironment.NONE, 512L << 20, 1_000_000_000L, 1L << 20, Duration.ofMinutes(15), startWithin);
    }

    /** The arm on the short config: a start gives up after 2 s plus the 1 s seal deadline. */
    KubernetesSignInRuntime runtime() {
        return new KubernetesSignInRuntime(client, MockUnits.shortConfig());
    }

    static SignInRuntime.Handle handle(String unitId) {
        return new SignInRuntime.Handle(unitId, SignInNames.pod(unitId));
    }

    CompletableFuture<SignInRuntime.Handle> startInBackground(KubernetesSignInRuntime runtime, String unitId) {
        return startInBackground(runtime, unitId, step -> { });
    }

    CompletableFuture<SignInRuntime.Handle> startInBackground(KubernetesSignInRuntime runtime, String unitId,
            Consumer<SignInStep> steps) {
        Consumer<String> ignored = line -> { };
        return CompletableFuture.supplyAsync(() -> runtime.start(spec(unitId), ignored, steps));
    }

    /** A pod and its policy as a start would leave them, owned by a placeholder uid. */
    Pod seed(String unitId) {
        Pod pod = client.pods().inNamespace(NAMESPACE)
                .resource(SignInPod.of(spec(unitId), MockUnits.shortConfig(), "TEST-key")).create();
        client.network().v1().networkPolicies().inNamespace(NAMESPACE).resource(SignInPod.policy(unitId,
                MockUnits.shortConfig(), new OwnerReferenceBuilder().withApiVersion("v1").withKind("Pod")
                        .withName(pod.getMetadata().getName()).withUid("TEST-uid").build())).create();
        return pod;
    }

    Pod pod(String unitId) {
        return client.pods().inNamespace(NAMESPACE).withName(SignInNames.pod(unitId)).get();
    }

    NetworkPolicy policy(String unitId) {
        return client.network().v1().networkPolicies().inNamespace(NAMESPACE).withName(SignInNames.pod(unitId)).get();
    }

    /** What a kubelet would write once the seal passed and the command runs. */
    void markRunning(String unitId) {
        setStatus(unitId, "Running", List.of(ended(SignInPod.SEAL, 0), started(SignInPod.COURIER)),
                List.of(started(SignInPod.SIGN_IN)));
    }

    /** The command ended with {@code exit}, and the courier after it, restarted {@code courierRestarts} times. */
    void markEnded(String unitId, int exit, int courierRestarts) {
        ContainerStatus courier = new ContainerStatusBuilder(ended(SignInPod.COURIER, 0))
                .withRestartCount(courierRestarts).build();
        setStatus(unitId, exit == 0 ? "Succeeded" : "Failed", List.of(ended(SignInPod.SEAL, 0), courier),
                List.of(ended(SignInPod.SIGN_IN, exit)));
    }

    private void setStatus(String unitId, String phase, List<ContainerStatus> inits, List<ContainerStatus> containers) {
        String name = SignInNames.pod(unitId);
        new MockUnits(client).awaitPod(name);
        client.pods().inNamespace(NAMESPACE).withName(name).editStatus(pod -> new PodBuilder(pod)
                .withNewStatus()
                .withPhase(phase)
                .withInitContainerStatuses(inits)
                .withContainerStatuses(containers)
                .endStatus()
                .build());
    }

    static String podPath(String unitId) {
        return "/api/v1/namespaces/" + NAMESPACE + "/pods/" + SignInNames.pod(unitId);
    }

    static String courierLogPath(String unitId) {
        return podPath(unitId) + "/log?pretty=false&container=" + SignInPod.COURIER + "&limitBytes="
                + SignInWatch.MAX_COURIER_LOG_BYTES;
    }

    /** The one-byte read that comes before the sign-in command's log is followed. */
    static String logProbePath(String unitId) {
        return podPath(unitId) + "/log?pretty=false&container=" + SignInPod.SIGN_IN + "&limitBytes=1";
    }

    /** The followed log of the sign-in command, as fabric8 asks for it. */
    static String followPath(String unitId) {
        return podPath(unitId) + "/log?pretty=false&container=" + SignInPod.SIGN_IN + "&follow=true";
    }

    /** The mock server serves no pod log by itself: an empty one, for a start that must reach its follower. */
    static void allowLogs(KubernetesMockServer server, String unitId) {
        server.expect().get().withPath(logProbePath(unitId)).andReturn(200, "").always();
        server.expect().get().withPath(followPath(unitId)).andReturn(200, "").always();
    }

    static String policiesPath() {
        return "/apis/networking.k8s.io/v1/namespaces/" + NAMESPACE + "/networkpolicies";
    }

    /** A refusal whose message stands for the raw reply that must never reach a detail. */
    static Status forbidden() {
        return new StatusBuilder().withCode(403).withReason("Forbidden").withMessage("TEST-raw-reply").build();
    }

    /** The courier's public key, as the arm put it into the pod. */
    String publicKeyOf(String unitId) {
        List<String> args = PodFixtures.container(pod(unitId), SignInPod.COURIER).getArgs();
        return args.get(args.indexOf("--public-key") + 1);
    }

    /** Whether a follower thread of this sign-in is alive. */
    static boolean isFollowing(String unitId) {
        String name = "spire-signin-log-" + UnitNames.digest(unitId);
        return Thread.getAllStackTraces().keySet().stream().anyMatch(thread -> thread.getName().equals(name));
    }

    /** Waits until the wall clock is in a later second than {@code created}, the precision of a creation time. */
    static void waitPast(String created) throws InterruptedException {
        Instant instant = Instant.parse(created);
        while (!Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).isAfter(instant)) {
            Thread.sleep(100);
        }
    }
}
