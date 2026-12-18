package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.fabric8.kubernetes.api.model.ContainerState;
import io.fabric8.kubernetes.api.model.ContainerStateBuilder;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** A check's duration, from the times the kubelet writes; and how long a verify holds the lane beyond its limit. */
class VerifyReportTest {
    /** The run worker checks its build lane's record age against this at startup, so a verify's removals must be in it. */
    @Test
    void theArmsHoldIsNeverLessThanWhatAVerifyAddsToItsTimeLimit() {
        KubernetesRuntimeConfig quick = MockUnits.shortConfig();
        Duration ofAVerify = VerifyObjects.REMOVE_WAIT.multipliedBy(3).plus(VerifyObjects.DROP_SECRET);

        assertTrue(quick.unitHoldWindow().compareTo(ofAVerify) < 0, "this config no longer shows the floor");
        assertEquals(ofAVerify, VerifyUnits.holdWindow(quick));
        assertEquals(PodFixtures.CONFIG.unitHoldWindow(), VerifyUnits.holdWindow(PodFixtures.CONFIG));
    }

    private static ContainerState ended(String started, String finished) {
        return new ContainerStateBuilder().withNewTerminated().withExitCode(0).withStartedAt(started)
                .withFinishedAt(finished).endTerminated().build();
    }

    @Test
    void aChecksDurationIsFromItsStartToItsEnd() {
        assertEquals(7000, VerifyReport.wallMillis(ended("2026-12-18T10:00:00Z", "2026-12-18T10:00:07Z")));
    }

    /** A result must never be lost for a time that is missing, unreadable or runs backwards. */
    @Test
    void aTimeThatCannotBeReadIsNoDuration() {
        assertEquals(0, VerifyReport.wallMillis(null));
        assertEquals(0, VerifyReport.wallMillis(ended(null, null)));
        assertEquals(0, VerifyReport.wallMillis(ended("TEST-not-a-time", "2026-12-18T10:00:07Z")));
        assertEquals(0, VerifyReport.wallMillis(ended("2026-12-18T10:00:07Z", "2026-12-18T10:00:00Z")));
        assertEquals(0, VerifyReport.wallMillis(new ContainerStateBuilder().withNewWaiting().endWaiting().build()));
    }
}
