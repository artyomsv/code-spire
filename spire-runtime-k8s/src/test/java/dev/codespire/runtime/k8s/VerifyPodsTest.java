package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.EnterpriseEnvironment;
import dev.codespire.runtime.VerifyUnitSpec;
import io.fabric8.kubernetes.api.model.Container;
import io.fabric8.kubernetes.api.model.EnvVar;
import io.fabric8.kubernetes.api.model.PersistentVolumeClaim;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.Quantity;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.Volume;
import io.fabric8.kubernetes.api.model.VolumeMount;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The objects of a verify attempt, as the arm builds them. The checks pod runs code the agent wrote, so the test reads
 * its whole manifest for anything it could use: a Secret, a token, the build's handoff, a way out.
 */
class VerifyPodsTest {
    private static final String RUN = VerifyMocks.RUN;
    private static final VerifyUnitSpec SPEC = VerifyMocks.spec("TEST-first --flag", "TEST-second", "TEST-third");
    private static final VerifyUnit UNIT = new VerifyUnit(SPEC, PodFixtures.CONFIG, PodFixtures.ANCHOR);
    private static final VerifyPods PODS = new VerifyPods(new DiskHandoff(null, "test-ns", PodFixtures.CONFIG.publish()));
    private static final Pod CHECKS = PODS.checks(UNIT, 600);
    private static final Pod PREPARE = PODS.prepare(UNIT, 600);

    private static List<String> names(List<Container> containers) {
        return containers.stream().map(Container::getName).toList();
    }

    private static Map<String, String> plain(Container container) {
        Map<String, String> values = new java.util.LinkedHashMap<>();
        for (EnvVar entry : container.getEnv()) {
            values.put(entry.getName(), entry.getValue());
        }
        return values;
    }

    @Test
    void theChecksAreInitContainersInOrderAndTheLastIsThePodsContainer() {
        assertEquals(List.of(PodSupport.SEAL, "check-0", "check-1"), names(CHECKS.getSpec().getInitContainers()));
        assertEquals(List.of("check-2"), names(CHECKS.getSpec().getContainers()));
        assertEquals("Never", CHECKS.getSpec().getRestartPolicy(), "a failed check must end the pod");
        assertEquals(600L, CHECKS.getSpec().getActiveDeadlineSeconds());
    }

    @Test
    void aCheckRunsTheCommandAsTypedInTheCheckedOutTree() {
        Container first = PodFixtures.container(CHECKS, "check-0");

        assertEquals(List.of("/bin/sh", "-c"), first.getCommand());
        assertEquals(List.of("TEST-first --flag"), first.getArgs(), "the line is one argument, never split");
        assertEquals(VerifyUnitSpec.WORKSPACE_PATH, first.getWorkingDir());
        assertEquals(VerifyMocks.AGENT_IMAGE, first.getImage());
    }

    @Test
    void aCheckHoldsNoSecretNoTokenAndNothingOfTheBuild() {
        for (Container check : PodFixtures.allContainers(CHECKS)) {
            assertTrue(check.getEnvFrom() == null || check.getEnvFrom().isEmpty(), check.getName() + " reads a Secret");
        }
        assertFalse(CHECKS.getSpec().getAutomountServiceAccountToken());
        for (Volume volume : CHECKS.getSpec().getVolumes()) {
            assertNull(volume.getSecret(), volume.getName());
            if (volume.getPersistentVolumeClaim() != null) {
                assertEquals(VerifyNames.claim(RUN, VerifyMocks.ATTEMPT), volume.getPersistentVolumeClaim().getClaimName(),
                        "the checks mount the build's handoff");
            }
        }
        assertEquals(Set.of(VerifyNames.WORKSPACE_VOLUME, VerifyNames.TMP_VOLUME),
                Set.copyOf(CHECKS.getSpec().getVolumes().stream().map(Volume::getName).toList()));
    }

    /** The claim's root belongs to root, so git refuses the tree as dubious unless it is named safe. */
    @Test
    void aChecksOnlyEnvironmentIsGitsSafeDirectory() {
        Map<String, String> expected = Map.of("GIT_CONFIG_COUNT", "1", "GIT_CONFIG_KEY_0", "safe.directory",
                "GIT_CONFIG_VALUE_0", "/workspace");
        for (String name : List.of("check-0", "check-1", "check-2")) {
            Container check = PodFixtures.container(CHECKS, name);
            assertEquals(expected, plain(check), name);
            assertEquals(List.of(VerifyNames.WORKSPACE_VOLUME, VerifyNames.TMP_VOLUME),
                    check.getVolumeMounts().stream().map(VolumeMount::getName).toList(), name);
        }
    }

    @Test
    void aChecksOwnVariableIsKeptBesideTheSafeDirectory() {
        ContainerSpec check = new ContainerSpec(VerifyMocks.AGENT_IMAGE, List.of("TEST-one"), Map.of("CI", "true"),
                SPEC.checks().getFirst().mounts(), List.of("/bin/sh", "-c"));

        List<EnvVar> environment = VerifyPods.environmentOf(check);

        assertEquals(Set.of("CI", "GIT_CONFIG_COUNT", "GIT_CONFIG_KEY_0", "GIT_CONFIG_VALUE_0"),
                Set.copyOf(environment.stream().map(EnvVar::getName).toList()));
    }

    @Test
    void aCheckHasTheVerifySpecsLimitsAndTheAgentsRequests() {
        Map<String, Quantity> limits = PodFixtures.container(CHECKS, "check-1").getResources().getLimits();
        Map<String, Quantity> requests = PodFixtures.container(CHECKS, "check-1").getResources().getRequests();

        assertEquals(new Quantity("2000m"), limits.get("cpu"));
        assertEquals(new Quantity(String.valueOf(4L << 30)), limits.get("memory"));
        assertEquals(new Quantity(PodFixtures.CONFIG.agentRequestCpu()), requests.get("cpu"));
        assertEquals(new Quantity(PodFixtures.CONFIG.agentRequestMemory()), requests.get("memory"));
    }

    /** This pod runs the agent's code, so its seal probes what the agent's pod probes; DNS is the control. */
    @Test
    void theChecksSealProbesTheApiServerAndTheNodeWithDnsAsItsControl() {
        List<String> arguments = PodFixtures.container(CHECKS, PodSupport.SEAL).getArgs();

        assertTrue(arguments.contains(PodFixtures.CONFIG.apiCanary()), arguments.toString());
        assertTrue(arguments.containsAll(PodFixtures.CONFIG.sealCanaries()), arguments.toString());
        assertTrue(arguments.contains(NodePlacement.nodeCanaryArgument()), arguments.toString());
        assertEquals(PodFixtures.CONFIG.dnsAddress(), arguments.get(arguments.indexOf("--control") + 1));
    }

    @Test
    void thePreparePodReadsTheHandoffAndWritesTheClaimWithItsEnvironmentFromItsSecret() {
        Container prepare = PodFixtures.container(PREPARE, VerifyNames.PREPARE);

        assertEquals(List.of(PodSupport.SEAL), names(PREPARE.getSpec().getInitContainers()));
        assertEquals(VerifyNames.secret(RUN, VerifyMocks.ATTEMPT), prepare.getEnvFrom().getFirst().getSecretRef().getName());
        assertTrue(prepare.getEnv() == null || prepare.getEnv().isEmpty(), "a value in the pod spec");
        VolumeMount handoff = prepare.getVolumeMounts().getFirst();
        assertEquals(VerifyUnitSpec.HANDOFF, handoff.getName());
        assertTrue(handoff.getReadOnly(), "the prepare pod could change what the agent left");
        assertFalse(prepare.getVolumeMounts().get(1).getReadOnly());
        assertEquals(VerifyUnitSpec.WORKSPACE_PATH, prepare.getVolumeMounts().get(1).getMountPath());
        assertEquals(UnitNames.handoffClaim(RUN),
                PREPARE.getSpec().getVolumes().getFirst().getPersistentVolumeClaim().getClaimName());
        assertFalse(PREPARE.getSpec().getAutomountServiceAccountToken());
    }

    @Test
    void theTwoPodsCarryTheirOwnRolesTheAttemptAndTheAnchor() {
        assertEquals(VerifyNames.PREPARE_ROLE, PREPARE.getMetadata().getLabels().get(UnitNames.ROLE_LABEL));
        assertEquals(VerifyNames.CHECKS_ROLE, CHECKS.getMetadata().getLabels().get(UnitNames.ROLE_LABEL));
        for (Pod pod : List.of(PREPARE, CHECKS)) {
            assertEquals(UnitNames.digest(RUN), pod.getMetadata().getLabels().get(UnitNames.UNIT_LABEL));
            assertEquals(VerifyNames.attempt(VerifyMocks.ATTEMPT),
                    pod.getMetadata().getLabels().get(VerifyNames.ATTEMPT_LABEL));
            assertEquals(List.of(PodFixtures.ANCHOR), pod.getMetadata().getOwnerReferences());
            assertTrue(pod.getMetadata().getName().length() <= 63, pod.getMetadata().getName());
        }
    }

    @Test
    void theChecksPolicyOpensDnsAndNothingElseAndTakesNothingIn() {
        NetworkPolicy policy = VerifyPolicies.checks(UNIT);

        assertEquals(List.of(UnitPolicies.toDns(PodFixtures.CONFIG)), policy.getSpec().getEgress());
        assertEquals(List.of("Ingress", "Egress"), policy.getSpec().getPolicyTypes());
        assertTrue(policy.getSpec().getIngress() == null || policy.getSpec().getIngress().isEmpty());
        assertEquals(CHECKS.getMetadata().getLabels(), policy.getSpec().getPodSelector().getMatchLabels());
        assertEquals(VerifyNames.policyOf(UNIT.checksPod()), policy.getMetadata().getName());
    }

    @Test
    void thePreparePolicyIsAPublishersWayOutForThePreparePodAlone() {
        NetworkPolicy policy = VerifyPolicies.prepare(UNIT);

        assertEquals(UnitPolicies.towardsTheWeb(PodFixtures.CONFIG), policy.getSpec().getEgress());
        assertTrue(policy.getSpec().getIngress() == null || policy.getSpec().getIngress().isEmpty());
        assertEquals(PREPARE.getMetadata().getLabels(), policy.getSpec().getPodSelector().getMatchLabels());
        assertFalse(policy.getSpec().getPodSelector().getMatchLabels().equals(CHECKS.getMetadata().getLabels()),
                "the way to the forge selects the pod that runs the agent's code");
    }

    @Test
    void theSecretIsThePrepareEnvironmentAndWhatTheDeploymentAddsToEveryContainer() {
        VerifyUnitSpec corporate = new VerifyUnitSpec(RUN, VerifyMocks.ATTEMPT, SPEC.prepare(), SPEC.checks(),
                new EnterpriseEnvironment(List.of(), Map.of("TEST_CA_VARIABLE", "TEST-value")), 4L << 30,
                2_000_000_000L, 2L << 30, Duration.ofSeconds(60));

        Secret secret = VerifyPods.secret(new VerifyUnit(corporate, PodFixtures.CONFIG, PodFixtures.ANCHOR));

        assertEquals(Set.of("SPIRE_CLONE_SECRET", "TEST_CA_VARIABLE"), secret.getData().keySet());
        assertEquals(VerifyNames.secret(RUN, VerifyMocks.ATTEMPT), secret.getMetadata().getName());
        assertTrue(secret.getImmutable());
        assertTrue(VerifySecrets.of(RUN, VerifyNames.attempt(VerifyMocks.ATTEMPT)).contains(secret.getMetadata().getName()),
                "a cancel, a park and a release must know this Secret's name: the arm may not list one");
    }

    @Test
    void theClaimIsOneNodesDiskOfTheVerifySpecsSize() {
        PersistentVolumeClaim claim = VerifyPods.claim(UNIT);

        assertEquals(List.of("ReadWriteOnce"), claim.getSpec().getAccessModes());
        assertEquals(new Quantity(String.valueOf(2L << 30)), claim.getSpec().getResources().getRequests().get("storage"));
        assertNull(claim.getSpec().getStorageClassName(), "an empty class would never bind");
        assertEquals(VerifyNames.attempt(VerifyMocks.ATTEMPT),
                claim.getMetadata().getLabels().get(VerifyNames.ATTEMPT_LABEL));
        assertEquals(List.of(PodFixtures.ANCHOR), claim.getMetadata().getOwnerReferences());
    }
}
