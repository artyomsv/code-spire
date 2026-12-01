package dev.codespire.runworker;

import dev.codespire.runtime.RuntimeType;
import dev.codespire.runtime.SignInRuntime;
import dev.codespire.runtime.docker.DockerSignInRuntime;
import dev.codespire.runtime.k8s.KubernetesRuntimeConfig;
import dev.codespire.runtime.k8s.KubernetesSignInRuntime;
import io.fabric8.kubernetes.client.KubernetesClient;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The sign-in composition root (M5 slice 5): the runtime setting picks the arm, and the Kubernetes arm is handed the
 * run arm's cluster client and config. Docker-free and cluster-free: building an arm opens no socket.
 */
class WorkerSignInRuntimeTest {

    /** Each supplier fails the test if it is asked: the Docker arm must ask for neither. */
    private static final Supplier<KubernetesClient> NO_CLIENT = () -> {
        throw new AssertionError("the Docker sign-in arm asked for a cluster client");
    };

    private static final Supplier<KubernetesRuntimeConfig> NO_CONFIG = () -> {
        throw new AssertionError("the Docker sign-in arm asked for the cluster settings");
    };

    /** A client that answers nothing: building the arm must not call the cluster. */
    private static KubernetesClient unusedClient() {
        return (KubernetesClient) Proxy.newProxyInstance(WorkerSignInRuntimeTest.class.getClassLoader(),
                new Class<?>[] {KubernetesClient.class}, (proxy, method, arguments) -> {
                    throw new AssertionError("building the sign-in arm called the cluster: " + method.getName());
                });
    }

    @Test
    void dockerSelectsTheDockerArm() {
        SignInRuntime runtime = WorkerSignInRuntime.select(" Docker ", NO_CLIENT, NO_CONFIG);

        assertEquals(RuntimeType.DOCKER, runtime.type());
        assertInstanceOf(DockerSignInRuntime.class, runtime);
    }

    @Test
    void kubernetesSelectsTheKubernetesArm() {
        SignInRuntime runtime = WorkerSignInRuntime.select("kubernetes", WorkerSignInRuntimeTest::unusedClient,
                () -> WorkerRuntimesTest.clusterConfig("test-runs"));

        assertEquals(RuntimeType.KUBERNETES, runtime.type());
        assertInstanceOf(KubernetesSignInRuntime.class, runtime);
    }

    /** The Docker arm is built without a cluster client or cluster settings: a Docker worker has neither. */
    @Test
    void theKubernetesArmIsNotBuiltOnDocker() {
        WorkerSignInRuntime signIn = new WorkerSignInRuntime();
        signIn.runtimeName = Optional.of("docker");
        signIn.runtimes = new WorkerRuntimes() {
            @Override
            KubernetesClient kubernetesClient() {
                return NO_CLIENT.get();
            }

            @Override
            synchronized KubernetesRuntimeConfig kubernetesConfig() {
                return NO_CONFIG.get();
            }
        };

        assertInstanceOf(DockerSignInRuntime.class, signIn.signInRuntime());
    }

    /** The producer takes the client and the config from the run arm's root, so the config is built once. */
    @Test
    void theKubernetesArmGetsTheRunArmsClientAndConfig() {
        List<String> asked = new ArrayList<>();
        WorkerSignInRuntime signIn = new WorkerSignInRuntime();
        signIn.runtimeName = Optional.of("kubernetes");
        signIn.runtimes = new WorkerRuntimes() {
            @Override
            KubernetesClient kubernetesClient() {
                asked.add("client");
                return unusedClient();
            }

            @Override
            synchronized KubernetesRuntimeConfig kubernetesConfig() {
                asked.add("config");
                return WorkerRuntimesTest.clusterConfig("test-runs");
            }
        };

        assertInstanceOf(KubernetesSignInRuntime.class, signIn.signInRuntime());
        assertEquals(List.of("client", "config"), asked);
    }

    @Test
    void anUnknownRuntimeRefusesStartupNamingTheVariable() {
        for (String name : new String[] {null, "", "TEST-podman"}) {
            IllegalStateException refusal = assertThrows(IllegalStateException.class,
                    () -> WorkerSignInRuntime.select(name, NO_CLIENT, NO_CONFIG));
            assertTrue(refusal.getMessage().contains("SPIRE_RUN_RUNTIME"), refusal.getMessage());
        }
    }
}
