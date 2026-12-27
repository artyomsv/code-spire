package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.fabric8.kubernetes.api.model.ContainerStatus;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** When a pod without a node moves its unit. The time is the test's own; nothing sleeps. */
class FullNodeWaitTest {

    private static final Duration LIMIT = Duration.ofSeconds(60);
    private static final Optional<String> NOT_YET = Optional.empty();

    private final FullNodeWait wait = FullNodeWait.of(LIMIT);

    private static Pod refused(String reason, String message) {
        return new PodBuilder().withNewMetadata().withName("TEST-pod").endMetadata().withNewSpec().endSpec()
                .withNewStatus().withPhase("Pending").addNewCondition().withType("PodScheduled").withStatus("False")
                .withReason(reason).withMessage(message).endCondition().endStatus().build();
    }

    private static Pod full() {
        return refused("Unschedulable", MovingUnit.FULL);
    }

    private static long at(long seconds) {
        return Duration.ofSeconds(seconds).toNanos();
    }

    @Test
    void aRefusalCountsOnceItHasLasted() {
        assertEquals(NOT_YET, wait.over(full(), at(0)));
        assertEquals(NOT_YET, wait.over(full(), at(59)));
        assertEquals(Optional.of(MovingUnit.FULL), wait.over(full(), at(60)));
    }

    @Test
    void aRefusalThatPassedStartsTheTimeAgain() {
        wait.over(full(), at(0));
        wait.over(refused("SchedulerError", "TEST"), at(30));

        assertEquals(NOT_YET, wait.over(full(), at(61)));
    }

    @Test
    void aWaitThatNeverGivesUpNeverMovesAUnit() {
        FullNodeWait never = FullNodeWait.never();
        never.over(full(), at(0));

        assertEquals(NOT_YET, never.over(full(), at(100_000)));
    }

    /** It may already run something, whatever an old condition still says. */
    @Test
    void aPodWithANodeIsNotWithoutOne() {
        Pod placed = new PodBuilder(full()).editSpec().withNodeName(MovingUnit.NODE_A).endSpec().build();

        assertEquals(Optional.empty(), FullNodeWait.unplaced(placed));
    }

    @Test
    void aPodWithAContainerIsNotWithoutANode() {
        ContainerStatus seal = MockUnits.ended(UnitPod.SEAL, 0);
        Pod ran = new PodBuilder(full()).editStatus().withInitContainerStatuses(seal).endStatus().build();

        assertEquals(Optional.empty(), FullNodeWait.unplaced(ran));
    }

    @Test
    void aFullNodeIsNamedInWords() {
        String named = FullNodeWait.named("TEST-headline", full());

        assertTrue(named.startsWith("no node with room was found for the pod TEST-pod: "), named);
        assertTrue(named.endsWith("TEST-headline"), named);
    }

    /** The scheduler refuses a pod for its disk with the same reason, and more room would not help it. */
    @Test
    void aDiskThatNoNodeCanMountIsNotCalledAFullNode() {
        Pod noDisk = refused("Unschedulable", "0/3 nodes are available: 3 node(s) had volume node affinity conflict.");

        assertEquals("TEST-headline", FullNodeWait.named("TEST-headline", noDisk));
    }
}
