package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.harness.codex.CodexAdapter;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.SignInUnitSpec;
import dev.codespire.runtime.VerifyUnitSpec;
import io.fabric8.kubernetes.client.utils.Serialization;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.junit.jupiter.api.Test;

/**
 * The chart sizes the run namespace's quota with the limits this worker gives an agent and a sign-in, and with the
 * disk it gives a check. They are repeated in the chart's {@code files/unit-sizes.yaml}; {@code ChartUnitSizesTest} in
 * spire-runtime-k8s holds the rest.
 */
class ChartAgentLimitsTest {

    private static final Path SIZES = TestImages.repoRoot().resolve("deploy/helm/spire/files/unit-sizes.yaml");

    private final RunUnitBuilderVerifyTest units = new RunUnitBuilderVerifyTest();

    @Test
    void theChartCountsTheLimitsOfAnAgent() throws Exception {
        RunUnitSpec build = units.builder.builtHeld(units.held(), new CodexAdapter()).unit();

        assertLimits("unitPod", build.nanoCpus(), build.memoryBytes());
    }

    /** The commands of a check take the place of the agent in its slot. */
    @Test
    void aCheckHasTheLimitsOfAnAgent() throws Exception {
        VerifyUnitSpec check = check();

        assertLimits("unitPod", check.nanoCpus(), check.memoryBytes());
    }

    @Test
    void theChartCountsTheLimitsOfASignIn() throws IOException {
        SignInWorkerFixture fixture = new SignInWorkerFixture();
        HarnessSignInWorker worker = fixture.worker();
        worker.threads = Runnable::run;
        fixture.runtime.onStart = steps -> { throw new IllegalStateException("TEST: only the unit is read"); };

        worker.onCommand(Message.of(SignInWorkerFixture.start(SignInWorkerFixture.SIGN_IN)));

        SignInUnitSpec signIn = fixture.runtime.started;
        assertNotNull(signIn, "the sign-in started no unit");
        assertLimits("signInPod", signIn.nanoCpus(), signIn.memoryBytes());
    }

    /** A check's claim has this size whatever disk the deployment gives a build. */
    @Test
    void theChartCountsTheDiskOfACheck() throws Exception {
        assertEquals(check().diskBytes(), sizes().path("checkDiskMi").asLong() << 20);
    }

    private VerifyUnitSpec check() throws Exception {
        return units.successors.verifyUnit(units.held(), units.verify(600, "TEST-check"));
    }

    private static void assertLimits(String pod, long nanoCpus, long memoryBytes) throws IOException {
        JsonNode limits = sizes().path(pod).path("agentLimits");

        assertEquals(nanoCpus, limits.path("cpuMillis").asLong() * 1_000_000L);
        assertEquals(memoryBytes, limits.path("memoryMi").asLong() << 20);
    }

    private static JsonNode sizes() throws IOException {
        return Serialization.unmarshal(Files.readString(SIZES), JsonNode.class);
    }
}
