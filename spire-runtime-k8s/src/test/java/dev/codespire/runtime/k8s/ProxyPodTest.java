package dev.codespire.runtime.k8s;

import static dev.codespire.runtime.k8s.PodFixtures.CONFIG;
import static dev.codespire.runtime.k8s.PodFixtures.container;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.fabric8.kubernetes.api.model.Container;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.Probe;
import io.fabric8.kubernetes.api.model.Volume;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

class ProxyPodTest {

    private final Pod pod = PodFixtures.proxyPod();

    @Test
    void sealRunsFirstWithTheWorkerCanaryAndDnsAsItsControl() {
        assertEquals(1, pod.getSpec().getInitContainers().size());
        Container seal = pod.getSpec().getInitContainers().get(0);
        assertEquals("seal", seal.getName());
        assertEquals(List.of("spire-seal"), seal.getCommand());
        assertFalse(seal.getArgs().contains(CONFIG.apiCanary()));
        assertEquals("TEST-publisher:TEST", seal.getImage());
    }

    /** The worker's canary may not be listening, and a refusal reads as blocked; the kubelet always listens. */
    @Test
    void theSealAlsoProbesItsOwnNodesKubelet() {
        Container seal = container(pod, "seal");

        assertEquals(List.of("--canary", "192.0.2.10:9999", "--canary", "$(SPIRE_NODE_IP):10250",
                "--control", "192.0.2.53:53", "--rounds", "5", "--timeout-ms", "500", "--interval-ms", "250",
                "--deadline-s", "60"), seal.getArgs());
        assertEquals(List.of(NodePlacement.nodeIp()), seal.getEnv());
    }

    @Test
    void withTheNodeCanaryOffTheSealHasNoNodeTargetAndNoEnvironmentEntry() {
        Container seal = container(PodFixtures.proxyPodWithoutNodeCanary(), "seal");

        assertEquals(List.of("--canary", "192.0.2.10:9999", "--control", "192.0.2.53:53", "--rounds", "5",
                "--timeout-ms", "500", "--interval-ms", "250", "--deadline-s", "60"), seal.getArgs());
        assertTrue(seal.getEnv() == null || seal.getEnv().isEmpty(), String.valueOf(seal.getEnv()));
    }

    @Test
    void theFetchProxyClosesOnPortEightEightNineZeroAndAfterTheStartTheSealAndTheInitTimeout() {
        // 60 s to start the unit pod, 60 s for its seal, then the whole 90 s init timeout for the clone.
        assertEquals(List.of("spire-fetch-proxy", "8890", "210"), container(pod, "fetch-proxy").getCommand());
        assertEquals(List.of("model-proxy", "egress-proxy", "fetch-proxy"),
                pod.getSpec().getContainers().stream().map(Container::getName).toList());
    }

    @Test
    void theModelProxyAndEgressProxyHaveTcpStartupProbes() {
        Probe model = container(pod, "model-proxy").getStartupProbe();
        assertEquals(8080, model.getTcpSocket().getPort().getIntVal());
        assertEquals(120, model.getPeriodSeconds() * model.getFailureThreshold());
        Probe egress = container(pod, "egress-proxy").getStartupProbe();
        assertEquals(8888, egress.getTcpSocket().getPort().getIntVal());
        assertEquals(20, egress.getPeriodSeconds() * egress.getFailureThreshold());
        assertTrue(container(pod, "egress-proxy").getCommand() == null
                || container(pod, "egress-proxy").getCommand().isEmpty());
    }

    @Test
    void spireEgressResolvesToLoopback() {
        assertEquals(1, pod.getSpec().getHostAliases().size());
        assertEquals("127.0.0.1", pod.getSpec().getHostAliases().get(0).getIp());
        assertEquals(List.of("spire-egress"), pod.getSpec().getHostAliases().get(0).getHostnames());
    }

    @Test
    void theProxiesHaveAReadOnlyRootAndAnEmptyDirTmp() {
        for (Container proxy : pod.getSpec().getContainers()) {
            assertEquals(true, proxy.getSecurityContext().getReadOnlyRootFilesystem(), proxy.getName());
            assertEquals(1, proxy.getVolumeMounts().size(), proxy.getName());
            assertEquals("/tmp", proxy.getVolumeMounts().get(0).getMountPath(), proxy.getName());
            Volume tmp = pod.getSpec().getVolumes().stream()
                    .filter(volume -> volume.getName().equals(proxy.getVolumeMounts().get(0).getName()))
                    .findFirst().orElseThrow();
            assertEquals("Memory", tmp.getEmptyDir().getMedium(), proxy.getName());
        }
    }

    @Test
    void theModelProxyMountsNothingOfTheUnit() {
        List<String> mounted = container(pod, "model-proxy").getVolumeMounts().stream()
                .map(mount -> mount.getMountPath()).toList();
        assertEquals(List.of("/tmp"), mounted);
        assertTrue(pod.getSpec().getVolumes().stream().noneMatch(volume -> volume.getSecret() != null));
    }

    @Test
    void itsDeadlineIsABackstop() {
        // start timeout 60 s + the unit pod's 810 s + drain 60 s + slack 60 s
        assertEquals(990L, pod.getSpec().getActiveDeadlineSeconds());
    }

    @Test
    void itsDeadlineGrowsWithTheStartTimeout() {
        // The unit pod may be created a whole start timeout after this one and still live its own deadline.
        KubernetesRuntimeConfig base = PodFixtures.CONFIG;
        KubernetesRuntimeConfig slowStart = new KubernetesRuntimeConfig(base.namespace(), base.publisherImage(),
                base.egressImage(), base.sealCanaries(), base.apiCanary(), base.dnsAddress(), base.dnsNamespace(),
                base.dnsLabels(), base.extraAllowedCidrs(), base.extraDeniedCidrs(), base.sealRounds(),
                base.sealTimeout(), base.sealDeadline(), Duration.ofSeconds(600), base.initTimeout(),
                base.agentRequestCpu(), base.agentRequestMemory(), base.nodeCanary());

        Pod slow = ProxyPod.of(PodFixtures.spec(), slowStart, PodFixtures.ANCHOR);

        // The start timeout counts twice: before the unit pod exists, and in its own deadline.
        assertEquals(990L + 2 * 540L, slow.getSpec().getActiveDeadlineSeconds());
    }

    @Test
    void theFetchProxyHasATcpStartupProbeOnItsPort() {
        Probe fetch = container(pod, "fetch-proxy").getStartupProbe();
        assertEquals(8889, fetch.getTcpSocket().getPort().getIntVal());
        assertEquals(20, fetch.getPeriodSeconds() * fetch.getFailureThreshold());
    }
}
