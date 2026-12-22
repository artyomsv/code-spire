package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.runtime.VerifyUnitSpec;
import io.fabric8.kubernetes.client.utils.Serialization;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * The chart sizes the run namespace's quota with the limits this worker gives an agent and a sign-in, and with the
 * disk it gives a check. They are repeated in the chart's {@code files/unit-sizes.yaml}; {@code ChartUnitSizesTest} in
 * spire-runtime-k8s holds the rest.
 */
class ChartAgentLimitsTest {

    private static final Path SIZES = TestImages.repoRoot().resolve("deploy/helm/spire/files/unit-sizes.yaml");

    @Test
    void theChartCountsTheLimitsOfAnAgent() throws IOException {
        JsonNode limits = agentLimitsOf("unitPod");

        assertEquals(RunUnitBuilder.NANO_CPUS, limits.path("cpuMillis").asLong() * 1_000_000L);
        assertEquals(RunUnitBuilder.MEMORY_BYTES, limits.path("memoryMi").asLong() << 20);
    }

    @Test
    void theChartCountsTheLimitsOfASignIn() throws IOException {
        JsonNode limits = agentLimitsOf("signInPod");

        assertEquals(SignInSession.NANO_CPUS, limits.path("cpuMillis").asLong() * 1_000_000L);
        assertEquals(SignInSession.MEMORY_BYTES, limits.path("memoryMi").asLong() << 20);
    }

    /** A check's claim has this size whatever disk the deployment gives a build. */
    @Test
    void theChartCountsTheDiskOfACheck() throws Exception {
        RunUnitBuilderVerifyTest checks = new RunUnitBuilderVerifyTest();
        VerifyUnitSpec check = checks.successors.verifyUnit(checks.held(), checks.verify(600, "TEST-check"));

        assertEquals(check.diskBytes(), sizes().path("checkDiskMi").asLong() << 20);
    }

    private static JsonNode agentLimitsOf(String pod) throws IOException {
        return sizes().path(pod).path("agentLimits");
    }

    private static JsonNode sizes() throws IOException {
        return Serialization.unmarshal(Files.readString(SIZES), JsonNode.class);
    }
}
