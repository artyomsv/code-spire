package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.fabric8.kubernetes.api.model.ContainerStatus;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** When a check has waited for its image for too long. The time is the test's own; nothing sleeps. */
class CheckImageWaitTest {
    private static final Duration START_TIMEOUT = Duration.ofSeconds(300);
    private static final ContainerStatus SEALED = MockUnits.ended(PodSupport.SEAL, 0);

    private final CheckImageWait wait = new CheckImageWait(2, START_TIMEOUT);

    private static Pod pod(ContainerStatus seal, ContainerStatus first, ContainerStatus second) {
        return new PodBuilder().withNewStatus().withInitContainerStatuses(seal, first).withContainerStatuses(second)
                .endStatus().build();
    }

    private static ContainerStatus waiting(int check, String reason) {
        return MockUnits.waiting(VerifyNames.check(check), reason);
    }

    private static long at(long seconds) {
        return Duration.ofSeconds(seconds).toNanos();
    }

    @Test
    void aRefusedPullIsOverAfterTheLimitOfAPullAndNotBefore() {
        Pod refused = pod(SEALED, waiting(0, "ErrImagePull"), VerifyMocks.notYet(1));

        assertFalse(wait.isOver(refused, at(0)));
        assertFalse(wait.isOver(refused, at(119)));
        assertTrue(wait.isOver(refused, at(120)));
    }

    /** The kubelet says nothing of a pull that hangs: the reason is the one of a container that waits for its turn. */
    @Test
    void aRegistryThatNeverAnswersIsOverAfterTheStartTimeout() {
        Pod silent = pod(SEALED, VerifyMocks.notYet(0), VerifyMocks.notYet(1));

        assertFalse(wait.isOver(silent, at(0)));
        assertFalse(wait.isOver(silent, at(299)));
        assertTrue(wait.isOver(silent, at(300)));
    }

    /** The second check's turn begins when the first one has passed, and not at the start of the pod. */
    @Test
    void theTurnOfTheSecondCheckIsCountedFromItsOwnBeginning() {
        Pod firstRuns = pod(SEALED, VerifyMocks.running(0), VerifyMocks.notYet(1));
        Pod firstPassed = pod(SEALED, VerifyMocks.exited(0, 0), VerifyMocks.notYet(1));

        assertFalse(wait.isOver(firstRuns, at(0)));
        assertFalse(wait.isOver(firstRuns, at(1000)), "a check that runs has its image");
        assertFalse(wait.isOver(firstPassed, at(1001)));
        assertTrue(wait.isOver(firstPassed, at(1301)));
    }

    @Test
    void theImageOfTheSealAndACheckThatFailedAreNoCheckWithoutAnImage() {
        Pod unsealed = pod(MockUnits.waiting(PodSupport.SEAL, "ErrImagePull"), VerifyMocks.notYet(0), VerifyMocks.notYet(1));
        Pod failed = pod(SEALED, VerifyMocks.exited(0, 1), VerifyMocks.notYet(1));

        assertFalse(wait.isWaiting(unsealed));
        assertFalse(wait.isWaiting(failed));
    }

    @Test
    void aContainerThatCannotBeMadeIsNoMissingImage() {
        assertFalse(wait.isWaiting(pod(SEALED, waiting(0, "CreateContainerConfigError"), VerifyMocks.notYet(1))));
    }
}
