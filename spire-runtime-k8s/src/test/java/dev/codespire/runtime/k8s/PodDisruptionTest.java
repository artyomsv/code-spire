package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.runtime.Finalization;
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

    /** A new pod would fill it again, so a restart would only pay for the same end. */
    @Test
    void aPodThatFilledItsOwnVolumeIsNoDisruption() {
        String message = "Usage of EmptyDir volume \"TEST-workspace\" exceeds the limit \"1Gi\". ";
        Pod byStatus = podWith(new PodStatusBuilder().withReason("Evicted").withMessage(message));
        Pod byCondition = podWith(new PodStatusBuilder().withReason("Evicted").addNewCondition()
                .withType("DisruptionTarget").withStatus("True").withReason("TerminationByKubelet").withMessage(message)
                .endCondition());

        assertEquals(Optional.empty(), PodDisruption.reasonOf(byStatus));
        assertEquals(Optional.empty(), PodDisruption.reasonOf(byCondition));
    }

    @Test
    void aFullVolumeIsNamedBesideTheAgentsExit() {
        Pod evicted = podWith(new PodStatusBuilder().withReason("Evicted")
                .withMessage("Usage of EmptyDir volume \"TEST-workspace\" exceeds the limit \"1Gi\". ")
                .withContainerStatuses(MockUnits.ended(UnitPod.AGENT, 137)));

        Finalization finalization = UnitOutcome.of(evicted, null);

        assertEquals(Finalization.salvaged(137, "agent exited 137" + UnitOutcome.VOLUME_FULL_NOTE), finalization);
        assertEquals(UnitOutcome.VOLUME_FULL_NOTE, finalization.beyondTheExit(), "the run's failure detail leaves it out");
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
