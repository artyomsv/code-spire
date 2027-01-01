package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.ImagePull;
import dev.codespire.runtime.RegistryCredential;
import dev.codespire.runtime.VerifyUnitSpec;
import io.fabric8.kubernetes.api.model.ContainerStatus;
import io.fabric8.kubernetes.api.model.ContainerStatusBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The wait for a checks pod whose image comes from a registry with a login of its own. */
@EnableKubernetesMockClient(crud = true)
class VerifyWaitImageTest {
    private static final String REGISTRY = "registry.example.test";
    private static final VerifyUnitSpec SPEC = VerifyMocks.spec("TEST-one")
            .withPull(new ImagePull(new RegistryCredential(REGISTRY, "TEST-user", "TEST-pull-value"), Set.of(REGISTRY + "/spire-check:TEST")));
    private static final ContainerStatus SEALED = MockUnits.ended(PodSupport.SEAL, 0);

    KubernetesClient client;
    KubernetesMockServer server;

    private MockUnits units;

    @BeforeEach
    void aChecksPod() {
        units = new MockUnits(client);
        client.pods().inNamespace(VerifyMocks.NAMESPACE)
                .resource(new VerifyPods(new HeldMocks(client).disk()).checks(VerifyMocks.unit(SPEC), 60)).create();
    }

    private VerifyWait.Awaited waited(KubernetesRuntimeConfig config, ContainerStatus seal, ContainerStatus check) {
        units.setStatus(VerifyMocks.checksPod(), new MockUnits.Status("Pending", null, List.of(seal), List.of(check)));
        return new VerifyWait(client, config).await(
                new VerifyWait.Target(VerifyMocks.checksPod(), VerifyNames.check(0), 1),
                new VerifyWait.Bounds(System.nanoTime() + Duration.ofMinutes(1).toNanos(), () -> true));
    }

    private static ContainerStatus waiting(String container, String reason) {
        return new ContainerStatusBuilder().withName(container).withImage(REGISTRY + "/check:TEST").withNewState()
                .withNewWaiting().withReason(reason).withMessage("TEST answer of " + REGISTRY).endWaiting().endState()
                .build();
    }

    /** The worker logs the detail. Both the kubelet's message and the name of the image have the address. */
    @Test
    void whyAPodDidNotStartNamesNoRegistry() {
        VerifyWait.Awaited uncreatable = waited(MockUnits.shortConfig(), SEALED,
                waiting(VerifyNames.check(0), "CreateContainerError"));
        VerifyWait.Awaited unsealed = waited(MockUnits.shortConfig(), waiting(PodSupport.SEAL, "ErrImagePull"),
                waiting(VerifyNames.check(0), "PodInitializing"));

        for (VerifyWait.Awaited ended : List.of(uncreatable, unsealed)) {
            assertEquals(VerifyWait.End.NOT_STARTED, ended.end());
            assertTrue(ended.detail().contains(VerifyMocks.checksPod()), ended.detail());
            assertFalse(ended.detail().contains(REGISTRY), ended.detail());
        }
    }

    /**
     * The seal used up the time of the pod's start, and only then does the check's pull begin. A seal deadline below zero
     * puts the end of that start before the end of the pull, with no status to change at the right moment.
     */
    @Test
    void aPullThatBeginsLateHasItsOwnLimit() {
        KubernetesRuntimeConfig config = MockUnits.shortConfig(Duration.ofSeconds(-3), Duration.ofSeconds(4));

        assertEquals(VerifyWait.End.NO_IMAGE, waited(config, SEALED, VerifyMocks.notYet(0)).end());
    }
}
