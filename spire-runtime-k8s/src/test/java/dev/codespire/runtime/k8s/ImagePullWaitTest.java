package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.fabric8.kubernetes.api.model.ContainerStatus;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** When an image that does not come ends a start. The time is the test's own; nothing sleeps. */
class ImagePullWaitTest {

    private static final Duration START_TIMEOUT = Duration.ofSeconds(300);

    private final ImagePullWait wait = new ImagePullWait(START_TIMEOUT);

    private static Pod agentIs(ContainerStatus status) {
        return new PodBuilder().withNewStatus().withContainerStatuses(status).endStatus().build();
    }

    private static Pod waiting(String reason) {
        return agentIs(MockUnits.waiting(UnitPod.AGENT, reason));
    }

    private static long at(long seconds) {
        return Duration.ofSeconds(seconds).toNanos();
    }

    @Test
    void anInvalidImageNameIsOverAtOnce() {
        assertTrue(wait.isOver(waiting("InvalidImageName"), at(0)));
    }

    @Test
    void aPullProblemIsOverAfterTheLimit() {
        assertFalse(wait.isOver(waiting("ErrImagePull"), at(0)));
        assertFalse(wait.isOver(waiting("ImagePullBackOff"), at(119)));
        assertTrue(wait.isOver(waiting("ImagePullBackOff"), at(120)));
    }

    @Test
    void theAlternatingReasonsAreOneProblem() {
        wait.isOver(waiting("ErrImagePull"), at(0));

        assertFalse(wait.isOver(waiting("ContainerCreating"), at(60)));
        assertTrue(wait.isOver(waiting("ImagePullBackOff"), at(120)), "the attempt between the two reset the time");
    }

    @Test
    void anImageThatCameAfterTheLimitIsNoProblem() {
        wait.isOver(waiting("ErrImagePull"), at(0));

        assertFalse(wait.isOver(waiting("ContainerCreating"), at(121)), "the last attempt succeeded");
    }

    @Test
    void aContainerThatStartedEndsTheProblem() {
        wait.isOver(waiting("ErrImagePull"), at(0));
        wait.isOver(agentIs(MockUnits.started(UnitPod.AGENT)), at(60));

        assertFalse(wait.isOver(waiting("ErrImagePull"), at(121)));
    }

    @Test
    void theLimitIsNeverLongerThanTheStartTimeout() {
        ImagePullWait shortWait = new ImagePullWait(Duration.ofSeconds(30));
        shortWait.isOver(waiting("ErrImagePull"), at(0));

        assertTrue(shortWait.isOver(waiting("ErrImagePull"), at(30)));
    }
}
