package dev.codespire.runworker;

import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.PublisherImages;
import dev.codespire.runtime.RegistryCredential;
import dev.codespire.runtime.RunRuntime;
import dev.codespire.runtime.RuntimeType;
import dev.codespire.runtime.docker.DockerRunRuntime;
import dev.codespire.runtime.k8s.KubernetesRunRuntime;
import dev.codespire.runtime.k8s.KubernetesRuntimeConfig;
import io.fabric8.kubernetes.client.KubernetesClient;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The composition root had no test at all, and it is the only place the registry credential is
 * handed to the thing that pulls.
 *
 * <p>Replacing {@code new DockerRunRuntime(enterprise.registryCredential().orElse(null))} with the
 * no-argument constructor makes every private pull anonymous — a private image comes back as NOT
 * FOUND — and nothing anywhere failed. That is the wiring-class shape this repository already
 * records for the dispatcher and the launcher: the logic on each side is tested and the line
 * joining them is not.
 *
 * <p>Docker-free, but for the name of the host: constructing the runtime opens no socket, and this asserts what it was
 * HANDED rather than what it can reach.
 */
class WorkerRuntimesTest {

    static WorkerRuntimes with(Optional<RegistryCredential> registry) {
        WorkerRuntimes runtimes = new WorkerRuntimes();
        runtimes.enterprise = RunLauncherTest.corporateFake(
                dev.codespire.runtime.EnterpriseEnvironment.NONE, List.of(), registry);
        runtimes.egressImage = "TEST-egress-proxy:1";
        return runtimes;
    }

    /** The egress proxy image is the deployment's to name, like the publisher image, and reaches the arm. */
    @Test
    void theConfiguredEgressImageReachesTheRuntime() {
        DockerRunRuntime runtime = (DockerRunRuntime) docker(with(Optional.empty()));

        assertEquals("TEST-egress-proxy:1", runtime.egressImage());
    }

    @Test
    void theConfiguredTaskLimitReachesTheRuntime() {
        WorkerRuntimes runtimes = with(Optional.empty());
        runtimes.limits.maxTasks = 1000;

        assertEquals(1000L, ((DockerRunRuntime) docker(runtimes)).agentTaskLimit());
    }

    @Test
    void theConfiguredRegistryCredentialReachesTheRuntimeThatPulls() {
        RegistryCredential configured =
                new RegistryCredential("registry.acme.example", "spire", "TEST-registry-secret");

        DockerRunRuntime runtime = (DockerRunRuntime) docker(with(Optional.of(configured)));

        // The credential itself, not what it matches: authFor is package-private to the arm,
        // and DockerRunRuntimeTest already proves the matching and the attachment. What is
        // untested anywhere else is whether this composition root hands it over at all.
        assertEquals(Optional.of(configured), runtime.registryCredential());
    }

    /** The ordinary deployment configures none, and every pull is anonymous. */
    @Test
    void anUnconfiguredWorkerPullsAnonymously() {
        DockerRunRuntime runtime = (DockerRunRuntime) docker(with(Optional.empty()));

        assertEquals(Optional.empty(), runtime.registryCredential());
    }

    /** Each supplier fails the test if it is asked: the Docker arm must ask for neither. */
    private static final Supplier<KubernetesClient> NO_CLIENT = () -> {
        throw new AssertionError("the Docker arm asked for a cluster client");
    };

    private static final Supplier<KubernetesRuntimeConfig> NO_CONFIG = () -> {
        throw new AssertionError("the Docker arm asked for the cluster settings");
    };

    private static RunRuntime docker(WorkerRuntimes runtimes) {
        return runtimes.select("docker", NO_CLIENT, NO_CONFIG);
    }

    /** A client that answers nothing: building the arm must not call the cluster. */
    static KubernetesClient unusedClient() {
        return (KubernetesClient) Proxy.newProxyInstance(WorkerRuntimesTest.class.getClassLoader(),
                new Class<?>[] {KubernetesClient.class}, (proxy, method, arguments) -> {
                    throw new AssertionError("building the arm called the cluster: " + method.getName());
                });
    }

    static KubernetesRuntimeConfig clusterConfig(String namespace) {
        return new KubernetesRuntimeConfig(namespace, "TEST-publisher:1", "TEST-egress:1", List.of("10.0.0.7:34084"),
                "10.96.0.1:443", "10.96.0.10:53", "kube-system", Map.of(), List.of(), List.of(), 5,
                Duration.ofMillis(500), Duration.ofSeconds(60), Duration.ofSeconds(300), Duration.ofSeconds(300),
                "250m", "1Gi", KubernetesRuntimeConfig.NodeCanary.KUBELET);
    }

    @Test
    void dockerIsSelectedByName() {
        assertEquals(RuntimeType.DOCKER, docker(with(Optional.empty())).type());
        assertEquals(RuntimeType.DOCKER, with(Optional.empty()).select(" Docker ", NO_CLIENT, NO_CONFIG).type());
    }

    /** A build that a store has leaves nothing here, so its row and not a unit remembers what its publisher did. */
    @Test
    void dockerRemovesTheWholeUnitOfAStoredBuildAndTakesPermitsBack() {
        PublicationRuntime runtime = (PublicationRuntime) docker(with(Optional.empty()));

        assertInstanceOf(PublisherImages.class, runtime);
        assertTrue(runtime.dropsKeptWork());
        assertTrue(runtime.takesBackPermits());
        assertFalse(runtime.unitOutlivesItsWork());
    }

    @Test
    void kubernetesIsSelectedByNameAndGetsItsConfig() {
        RunRuntime runtime = with(Optional.empty()).select("kubernetes", WorkerRuntimesTest::unusedClient,
                () -> clusterConfig("TEST-runs"));

        assertEquals(RuntimeType.KUBERNETES, runtime.type());
        assertEquals("TEST-runs", ((KubernetesRunRuntime) runtime).config().namespace());
    }

    /** Every worker on one run namespace sees the same units, and one on another namespace sees none of them. */
    @Test
    void theHostOfTheClusterArmIsItsRunNamespace() {
        WorkerRuntimes runtimes = with(Optional.empty());
        RunRuntime runtime = runtimes.select("kubernetes", WorkerRuntimesTest::unusedClient, () -> clusterConfig("TEST-runs"));

        assertEquals(Optional.of("TEST-runs"), runtimes.hostId(runtime));
    }

    /** The one case here that asks a daemon: the other tests of this module need one too. */
    @Test
    void theHostOfTheDockerArmIsWhatItsDaemonSays() {
        WorkerRuntimes runtimes = with(Optional.empty());
        DockerRunRuntime runtime = (DockerRunRuntime) docker(runtimes);

        Optional<String> host = runtimes.hostId(runtime);

        assertTrue(host.isPresent());
        assertEquals(runtime.daemonId(), host);
    }

    /** Its anchor stays and carries the mark, so nothing of a publication on Docker may change it. */
    @Test
    void kubernetesKeepsItsUnitAndItsTimesForAStoredBuild() {
        PublicationRuntime runtime = (PublicationRuntime) with(Optional.empty()).select("kubernetes",
                WorkerRuntimesTest::unusedClient, () -> clusterConfig("TEST-runs"));

        assertTrue(runtime.unitOutlivesItsWork());
        assertEquals(runtime.publishWindow(), runtime.storedPublishWindow());
        assertEquals(runtime.unitHoldWindow(), runtime.fetchWindow());
        assertEquals(Duration.ZERO, runtime.keepWindow());
    }

    @Test
    void anUnsetOrUnknownRuntimeRefusesStartupNamingTheVariable() {
        for (String name : new String[] {null, "", "TEST-podman"}) {
            IllegalStateException refusal = assertThrows(IllegalStateException.class,
                    () -> with(Optional.empty()).select(name, NO_CLIENT, NO_CONFIG));
            assertTrue(refusal.getMessage().contains("SPIRE_RUN_RUNTIME"), refusal.getMessage());
        }
    }

    @Test
    void theDockerArmIsNotBuiltWhenKubernetesIsSelected() {
        RunRuntime runtime = with(Optional.empty()).select("kubernetes", WorkerRuntimesTest::unusedClient,
                () -> clusterConfig("TEST-runs"));

        assertInstanceOf(KubernetesRunRuntime.class, runtime);
        assertFalse(runtime instanceof DockerRunRuntime);
    }
}
