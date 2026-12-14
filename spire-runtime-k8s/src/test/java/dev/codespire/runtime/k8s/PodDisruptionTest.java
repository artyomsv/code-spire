package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.api.model.PodStatusBuilder;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** What says that the cluster took a pod away. */
class PodDisruptionTest {

    private static Pod podWith(PodStatusBuilder status) {
        return new PodBuilder().withStatus(status.withPhase("Failed").build()).build();
    }

    private static PodStatusBuilder disruptionTarget(String value) {
        return new PodStatusBuilder().addNewCondition().withType("DisruptionTarget").withStatus(value)
                .withReason("EvictionByEvictionAPI").endCondition();
    }

    @Test
    void theDisruptionConditionsReasonIsUsed() {
        assertEquals(Optional.of("EvictionByEvictionAPI"), PodDisruption.reasonOf(podWith(disruptionTarget("True"))));
    }

    @Test
    void aFalseConditionIsNoDisruption() {
        assertEquals(Optional.empty(), PodDisruption.reasonOf(podWith(disruptionTarget("False"))));
    }

    @Test
    void thePodsOwnReasonIsUsedWithoutACondition() {
        assertEquals(Optional.of("Evicted"),
                PodDisruption.reasonOf(podWith(new PodStatusBuilder().withReason("Evicted"))));
    }

    @Test
    void theDeadlineIsNoDisruption() {
        assertEquals(Optional.empty(),
                PodDisruption.reasonOf(podWith(new PodStatusBuilder().withReason(UnitOutcome.DEADLINE_EXCEEDED))));
    }

    @Test
    void aContainersOwnReasonIsNoDisruption() {
        assertEquals(Optional.empty(), PodDisruption.reasonOf(podWith(new PodStatusBuilder()
                .withContainerStatuses(MockUnits.ended(UnitPod.AGENT, 137, "OOMKilled")))));
    }

    @Test
    void aPodWithNoStatusIsNoDisruption() {
        assertEquals(Optional.empty(), PodDisruption.reasonOf(new PodBuilder().build()));
    }
}
