package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.runtime.EnterpriseEnvironment;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.SignInUnitSpec;
import io.fabric8.kubernetes.api.model.Container;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.Quantity;
import io.fabric8.kubernetes.api.model.ResourceRequirements;
import io.fabric8.kubernetes.client.utils.Serialization;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/**
 * The chart refuses a quota that cannot hold its slots, and it counts with {@code files/unit-sizes.yaml}. That file
 * repeats what this arm asks for, so each pod is built here, added up by Kubernetes' rule and compared with it.
 */
class ChartUnitSizesTest {

    /** The Gradle test task runs in the module's directory. */
    private static final Path SIZES = Path.of("..", "deploy", "helm", "spire", "files", "unit-sizes.yaml");

    private static final long CHECK_SECONDS = 600;

    private static final BigDecimal MEBIBYTE = BigDecimal.valueOf(1L << 20);

    private static final JsonNode CHART = read();

    /** The chart's default, one under the least request of the unit pod, and one over every agent limit. */
    private static final List<Size> AGENT_REQUESTS = List.of(new Size(250, 1024), new Size(100, 64), new Size(4000, 8192));

    /** CPU in millicores and memory in Mi, as the chart counts them. */
    private record Size(long cpuMillis, long memoryMi) {

        static final Size NONE = new Size(0, 0);

        Size plus(Size other) {
            return new Size(cpuMillis + other.cpuMillis, memoryMi + other.memoryMi);
        }

        Size max(Size other) {
            return new Size(Math.max(cpuMillis, other.cpuMillis), Math.max(memoryMi, other.memoryMi));
        }

        Size min(Size other) {
            return new Size(Math.min(cpuMillis, other.cpuMillis), Math.min(memoryMi, other.memoryMi));
        }

        boolean fitsIn(Size other) {
            return cpuMillis <= other.cpuMillis && memoryMi <= other.memoryMi;
        }
    }

    @Test
    void theUnitPodIsAsLargeAsTheChartCounts() {
        for (Size request : AGENT_REQUESTS) {
            Pod pod = UnitPod.of(new UnitContext(unit(), config(request), PodFixtures.ANCHOR), PodFixtures.PROXY_IP);

            assertEquals(agentPodRequest("unitPod", request), requestsOf(pod), "requests with an agent of " + request);
            assertEquals(chart("unitPod", "limits"), limitsOf(pod));
        }
    }

    @Test
    void theProxyPodIsAsLargeAsTheChartCounts() {
        assertPod("proxyPod", ProxyPod.of(unit(), PodFixtures.CONFIG, PodFixtures.ANCHOR));
    }

    @Test
    void theWebPodIsAsLargeAsTheChartCounts() {
        assertPod("webPod", WebPod.of(new UnitContext(unit(), PodFixtures.CONFIG, PodFixtures.ANCHOR)));
        assertPod("webPod", VerifyPods.web(check(PodFixtures.CONFIG), CHECK_SECONDS));
    }

    /** The chart counts a review's pod for every slot; a build's has no sidecar, and may never be the larger one. */
    @Test
    void theUnitPodOfABuildIsNoLargerThanTheChartCounts() {
        for (Size request : AGENT_REQUESTS) {
            KubernetesRuntimeConfig config = config(request);
            for (RunUnitSpec build : List.of(TestUnits.pushing(PodFixtures.RUN), TestUnits.held(PodFixtures.RUN),
                    TestUnits.continued(PodFixtures.RUN, "TEST-run-previous"))) {
                Pod pod = UnitPod.of(new UnitContext(sized(build), config, PodFixtures.ANCHOR), PodFixtures.PROXY_IP, disk(config));

                assertFitsInTheUnitPod(pod, request);
            }
        }
    }

    @Test
    void theSignInPodIsAsLargeAsTheChartCounts() {
        for (Size request : AGENT_REQUESTS) {
            Pod pod = SignInPod.of(signIn(), config(request), "TEST-key");

            assertEquals(agentPodRequest("signInPod", request), requestsOf(pod), "requests with an agent of " + request);
            assertEquals(chart("signInPod", "limits"), limitsOf(pod));
        }
    }

    /** A new run worker makes them all while the one before it may still have every slot at work. */
    @Test
    void thePodsOfTheSelfCheckAreAsLargeAsTheChartCounts() {
        SelfCheckManifests.Scope scope = new SelfCheckManifests.Scope("TEST-check", PodFixtures.CONFIG, PodFixtures.ANCHOR);
        List<Pod> pods = new ArrayList<>(SelfCheckManifests.probes(scope, SelfCheckManifestsTest.WORKER, "192.0.2.40"));
        pods.add(SelfCheckManifests.listener(scope));

        assertEquals(CHART.path("selfCheck").path("pods").asInt(), pods.size());
        assertEquals(chart("selfCheck", "requests"), sum(pods, ChartUnitSizesTest::requestsOf));
        assertEquals(chart("selfCheck", "limits"), sum(pods, ChartUnitSizesTest::limitsOf));
    }

    private static Size sum(List<Pod> pods, Function<Pod, Size> side) {
        return pods.stream().map(side).reduce(Size.NONE, Size::plus);
    }

    /** The chart counts none of them: each has the slot after the agent's pod is gone, and takes its place. */
    @Test
    void thePodsThatComeAfterTheAgentAreNoLargerThanTheUnitPod() {
        for (Size request : AGENT_REQUESTS) {
            for (Pod pod : laterPods(config(request))) {
                assertFitsInTheUnitPod(pod, request);
            }
        }
    }

    private static void assertFitsInTheUnitPod(Pod pod, Size request) {
        String name = pod.getMetadata().getName() + " with an agent of " + request;

        assertTrue(requestsOf(pod).fitsIn(agentPodRequest("unitPod", request)), name + " requests " + requestsOf(pod));
        assertTrue(limitsOf(pod).fitsIn(chart("unitPod", "limits")), name + " limits " + limitsOf(pod));
    }

    /** The gate of a held build, the publisher of a run that pushes, and the two pods of a check. */
    private static List<Pod> laterPods(KubernetesRuntimeConfig config) {
        DiskHandoff disk = disk(config);
        UnitContext held = new UnitContext(TestUnits.held(PodFixtures.RUN), config, PodFixtures.ANCHOR);
        UnitContext pushing = new UnitContext(TestUnits.pushing(PodFixtures.RUN), config, PodFixtures.ANCHOR);
        VerifyUnit check = check(config);
        VerifyPods verify = new VerifyPods(disk);
        return List.of(PublisherPod.of(held, disk, LatePublisher.GATE), PublisherPod.of(pushing, disk),
                verify.prepare(check, CHECK_SECONDS), verify.checks(check, CHECK_SECONDS));
    }

    private static DiskHandoff disk(KubernetesRuntimeConfig config) {
        return new DiskHandoff(null, config.namespace(), config.publish());
    }

    private static VerifyUnit check(KubernetesRuntimeConfig config) {
        return new VerifyUnit(VerifyMocks.spec("TEST-first", "TEST-second"), config, PodFixtures.ANCHOR);
    }

    private static void assertPod(String name, Pod pod) {
        assertEquals(chart(name, "requests"), requestsOf(pod), name + " requests");
        assertEquals(chart(name, "limits"), limitsOf(pod), name + " limits");
    }

    /** The formula at the top of the chart's file, which {@code templates/_run-quota.tpl} applies. */
    private static Size agentPodRequest(String pod, Size request) {
        return request.min(chart(pod, "agentLimits")).plus(chart(pod, "besideAgent")).max(chart(pod, "leastRequests"));
    }

    private static Size requestsOf(Pod pod) {
        return effective(pod, ResourceRequirements::getRequests);
    }

    private static Size limitsOf(Pod pod) {
        return effective(pod, ResourceRequirements::getLimits);
    }

    /**
     * Kubernetes' rule: the containers and the native sidecars run together, and an init container runs beside the
     * sidecars that were started before it. The pod takes the larger of the two.
     */
    private static Size effective(Pod pod, Function<ResourceRequirements, Map<String, Quantity>> side) {
        Size sidecars = Size.NONE;
        Size starting = Size.NONE;
        for (Container init : pod.getSpec().getInitContainers()) {
            Size own = sizeOf(side.apply(init.getResources()));
            starting = starting.max(sidecars.plus(own));
            if ("Always".equals(init.getRestartPolicy())) {
                sidecars = sidecars.plus(own);
            }
        }
        Size running = sidecars;
        for (Container container : pod.getSpec().getContainers()) {
            running = running.plus(sizeOf(side.apply(container.getResources())));
        }
        return running.max(starting);
    }

    private static Size sizeOf(Map<String, Quantity> resources) {
        BigDecimal cores = Quantity.getAmountInBytes(resources.get("cpu"));
        BigDecimal bytes = Quantity.getAmountInBytes(resources.get("memory"));
        return new Size(cores.movePointRight(3).longValueExact(), bytes.divide(MEBIBYTE).longValueExact());
    }

    private static RunUnitSpec unit() {
        return sized(PodFixtures.spec());
    }

    /** With the agent limits the chart counts. */
    private static RunUnitSpec sized(RunUnitSpec base) {
        Size limits = chart("unitPod", "agentLimits");
        return new RunUnitSpec(base.runId(), base.init(), base.agent(), base.publisher(), base.enterprise(),
                base.egress(), base.modelProxy(), limits.memoryMi() << 20, limits.cpuMillis() * 1_000_000L,
                base.diskBytes(), base.wallClock(), base.inputs(), base.fetchHosts(), null);
    }

    private static SignInUnitSpec signIn() {
        Size limits = chart("signInPod", "agentLimits");
        return new SignInUnitSpec(SignInPodTest.UNIT_ID, "TEST-agent:TEST", List.of("test-login"), "/TEST/home/auth.json",
                EnterpriseEnvironment.NONE, limits.memoryMi() << 20, limits.cpuMillis() * 1_000_000L, 1L << 20,
                Duration.ofMinutes(15), Duration.ofMinutes(4));
    }

    private static KubernetesRuntimeConfig config(Size request) {
        KubernetesRuntimeConfig base = PodFixtures.CONFIG;
        return new KubernetesRuntimeConfig(base.namespace(), base.publisherImage(), base.egressImage(),
                base.sealCanaries(), base.apiCanary(), base.dnsAddress(), base.dnsNamespace(), base.dnsLabels(),
                base.extraAllowedCidrs(), base.extraDeniedCidrs(), base.sealRounds(), base.sealTimeout(),
                base.sealDeadline(), base.unitStartTimeout(), base.initTimeout(), request.cpuMillis() + "m",
                request.memoryMi() + "Mi", base.nodeCanary());
    }

    private static Size chart(String pod, String part) {
        JsonNode size = CHART.path(pod).path(part);
        assertTrue(size.path("cpuMillis").isInt() && size.path("memoryMi").isInt(),
                SIZES + " has no cpuMillis and memoryMi at " + pod + "." + part);
        return new Size(size.path("cpuMillis").asLong(), size.path("memoryMi").asLong());
    }

    private static JsonNode read() {
        try {
            return Serialization.unmarshal(Files.readString(SIZES), JsonNode.class);
        } catch (IOException e) {
            throw new IllegalStateException("cannot read the chart's unit sizes at " + SIZES.toAbsolutePath(), e);
        }
    }
}
