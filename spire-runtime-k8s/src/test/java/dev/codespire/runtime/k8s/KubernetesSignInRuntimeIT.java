package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.EnterpriseEnvironment;
import dev.codespire.runtime.SignInRuntime;
import dev.codespire.runtime.SignInRuntime.Exit;
import dev.codespire.runtime.SignInStep;
import dev.codespire.runtime.SignInUnitSpec;
import dev.codespire.secrets.SealedEnvelope;
import io.fabric8.kubernetes.api.model.ContainerStatus;
import io.fabric8.kubernetes.api.model.NodeAddress;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.client.KubernetesClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

/**
 * Sign-in pods that really run on kind with Calico, through a client that holds only the chart's Role
 * ({@link ChartRoleIT}). The "sign-in command" is a shell script in the test unit image; the seal and the courier are
 * the real publisher image. Each test has its own namespace, so the methods run at once.
 */
@Tag("kind")
@Execution(ExecutionMode.CONCURRENT)
class KubernetesSignInRuntimeIT {

    private static final String RESULT_PATH = "/signin/auth.json";

    private static final String MARKER = "TEST-credential-marker";

    private static final Duration EXIT_WAIT = Duration.ofSeconds(150);

    /** Prints the link and the code in colour, then writes the result as the vendor CLI would. */
    private static final String PROMPT_AND_FILE = "printf '\\033[1;32mTEST-https://test-vendor.example/device\\033[0m\\n';"
            + " printf 'Enter \\033[1mTEST-CODE-1234\\033[0m\\n'; sleep 3; printf " + MARKER + " > " + RESULT_PATH
            + "; exit 0";

    private String namespace;

    private KubernetesClient impersonating;

    private KubernetesSignInRuntime runtime;

    private SignInRuntime.Handle handle;

    private final List<SignInStep> steps = new CopyOnWriteArrayList<>();

    @AfterEach
    void removeEverything() {
        if (handle != null) {
            runtime.destroy(handle);
        }
        if (impersonating != null) {
            impersonating.close();
        }
        ClusterUnits.deleteNamespace(namespace);
    }

    private void start(String script, List<String> lines) {
        namespace = KindCluster.newNamespace("test-signin");
        impersonating = ChartRoleIT.impersonatingTheChartRole(namespace);
        runtime = new KubernetesSignInRuntime(impersonating, ClusterUnits.config(namespace));
        handle = runtime.start(spec(script), lines::add, steps::add);
    }

    static SignInUnitSpec spec(String script) {
        return new SignInUnitSpec("TEST-signin:" + UUID.randomUUID(), KindCluster.UNIT_IMAGE,
                List.of("/bin/sh", "-c", script), RESULT_PATH, EnterpriseEnvironment.NONE, 64L << 20, 250_000_000L,
                1L << 20, Duration.ofMinutes(5), Duration.ofMinutes(5));
    }

    @Test
    void aSignInPrintsItsPromptAndDeliversItsFile() throws InterruptedException {
        List<String> lines = new CopyOnWriteArrayList<>();
        start(PROMPT_AND_FILE, lines);

        assertEquals(SignInStep.UNIT_CREATED, steps.getFirst(), steps.toString());
        assertTrue(steps.indexOf(SignInStep.SEAL_PASSED) > 0, steps.toString());
        assertEquals(SignInStep.WAITING_FOR_CODE, steps.getLast(), steps.toString());
        assertEquals(steps.stream().distinct().sorted().toList(), steps, "in order, each once");
        assertEquals(new Exit.Observed(0), runtime.awaitExit(handle, EXIT_WAIT));
        awaitLines(lines, List.of("TEST-https://test-vendor.example/device", "Enter TEST-CODE-1234"));
        byte[] written = runtime.result(handle, RESULT_PATH).orElseThrow(() -> new AssertionError("no result"));

        assertArrayEquals(MARKER.getBytes(StandardCharsets.UTF_8), written);
    }

    @Test
    void theCouriersLogHoldsNoPlainText() {
        start(PROMPT_AND_FILE, new CopyOnWriteArrayList<>());
        assertEquals(new Exit.Observed(0), runtime.awaitExit(handle, EXIT_WAIT));
        ClusterUnits.awaitEnded(namespace, handle.reference());

        String log = KindCluster.client().pods().inNamespace(namespace).withName(handle.reference())
                .inContainer(SignInPod.COURIER).getLog();

        assertFalse(log.contains(MARKER), "the courier printed the plain text");
        assertEquals(1, log.lines().filter(line -> line.startsWith(SealedEnvelope.PREFIX)).count(), "one envelope");
    }

    @Test
    void aCommandThatWritesNothingHasNoResult() {
        start("echo TEST-nothing-written; sleep 2; exit 1", new CopyOnWriteArrayList<>());

        assertEquals(new Exit.Observed(1), runtime.awaitExit(handle, EXIT_WAIT));
        assertTrue(runtime.result(handle, RESULT_PATH).isEmpty());
    }

    /** Exit 10: no DNS; 11, 12, 13: the canary, the API service or a node's kubelet answered or refused. */
    @Test
    void theSignInContainerReachesDnsButNoPrivateAddress() {
        namespace = KindCluster.newNamespace("test-signin-reach");
        List<String> targets = new ArrayList<>(List.of(KindCluster.canaryTarget(), ClusterUnits.apiAddress()));
        targets.addAll(kubelets());
        StringBuilder script = new StringBuilder(
                "nslookup -type=a kubernetes.default.svc.cluster.local >/dev/null 2>&1 || exit 10; ");
        for (int index = 0; index < targets.size(); index++) {
            script.append("( ").append(KindCluster.tryDropOrReach(targets.get(index))).append(" ); [ $? -eq ")
                    .append(KindCluster.EXIT_DROPPED).append(" ] || exit ").append(11 + Math.min(index, 2))
                    .append("; ");
        }
        script.append("exit 0");
        impersonating = ChartRoleIT.impersonatingTheChartRole(namespace);
        runtime = new KubernetesSignInRuntime(impersonating, ClusterUnits.config(namespace));
        handle = runtime.start(spec(script.toString()), line -> { }, step -> { });

        assertEquals(new Exit.Observed(0), runtime.awaitExit(handle, EXIT_WAIT), "targets " + targets);
    }

    @Test
    void destroyRemovesThePodAndItsPolicy() {
        start("echo TEST-waiting; sleep 300", new CopyOnWriteArrayList<>());
        String name = handle.reference();

        assertTrue(runtime.destroy(handle));
        handle = null;

        assertNull(KindCluster.client().pods().inNamespace(namespace).withName(name).get());
        assertNull(KindCluster.client().network().v1().networkPolicies().inNamespace(namespace).withName(name).get());
        assertEquals(List.of(), runtime.discover(Duration.ZERO));
    }

    @Test
    void cancelEndsARunningSignInAndTheWaitReturns() throws Exception {
        start("echo TEST-waiting; sleep 300", new CopyOnWriteArrayList<>());
        CompletableFuture<Exit> waiting = CompletableFuture.supplyAsync(() -> runtime.awaitExit(handle, EXIT_WAIT));

        runtime.cancel(handle);

        Exit exit = waiting.get(60, TimeUnit.SECONDS);
        assertFalse(exit instanceof Exit.StillRunning, exit.toString());
    }

    @Test
    void theCourierIsNeverRestarted() {
        start(PROMPT_AND_FILE, new CopyOnWriteArrayList<>());
        assertEquals(new Exit.Observed(0), runtime.awaitExit(handle, EXIT_WAIT));

        Pod ended = ClusterUnits.awaitEnded(namespace, handle.reference());

        ContainerStatus courier = UnitStartFailure.statuses(ended).stream()
                .filter(status -> SignInPod.COURIER.equals(status.getName())).findFirst().orElseThrow();
        assertEquals(0, courier.getRestartCount());
        assertNotNull(UnitStart.exitOf(ended, SignInPod.COURIER), "the courier ended");
    }

    /** Every node's kubelet, {@code InternalIP:10250}. */
    private static List<String> kubelets() {
        List<String> kubelets = new ArrayList<>();
        KindCluster.client().nodes().list().getItems().forEach(node -> {
            for (NodeAddress address : node.getStatus().getAddresses()) {
                if ("InternalIP".equals(address.getType())) {
                    kubelets.add(address.getAddress() + ":" + KindCluster.KUBELET_PORT);
                }
            }
        });
        return kubelets;
    }

    /** The follower delivers on its own thread; the lines may arrive just after the exit was read. */
    private static void awaitLines(List<String> lines, List<String> expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!lines.containsAll(expected) && System.nanoTime() < deadline) {
            Thread.sleep(200);
        }
        assertTrue(lines.containsAll(expected), "lines " + lines);
    }
}
