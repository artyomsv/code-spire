package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.VerifyRun;
import io.fabric8.kubernetes.api.model.ContainerStatus;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What a verify reports when the image of a check does not come, on the mock API server. */
@EnableKubernetesMockClient(crud = true)
class VerifyUnitsImageTest {
    private static final VerifyMocks.Phase PENDING = new VerifyMocks.Phase("Pending", null);

    KubernetesClient client;
    KubernetesMockServer server;

    private VerifyMocks verify;

    @BeforeEach
    void aParkedBuild() {
        new HeldMocks(client).seedParked(VerifyMocks.RUN);
        verify = new VerifyMocks(client, server);
    }

    private static ContainerStatus withoutImage(int check, String reason) {
        return MockUnits.waiting(VerifyNames.check(check), reason);
    }

    /** A verify of two checks whose checks pod stays as the statuses say. */
    private VerifyRun runOf(ContainerStatus first, ContainerStatus second) {
        CompletableFuture<VerifyRun> verifying = verify.verifying(VerifyMocks.spec("TEST-one", "TEST-two"), () -> true);
        verify.prepares(VerifyMocks.HEAD);
        verify.checksAre(PENDING, first, second);
        return VerifyMocks.resultOf(verifying);
    }

    @Test
    void anImageThatCannotBePulledIsImageUnavailable() {
        VerifyRun run = runOf(withoutImage(0, "ImagePullBackOff"), VerifyMocks.notYet(1));

        assertEquals(VerifyRun.Prepare.PREPARED, run.prepare());
        assertTrue(run.imageUnavailable());
        assertFalse(run.timedOut());
        assertEquals(1, run.checks().size(), "the check after it never had its turn");
        assertNull(run.checks().getFirst().exitCode());
        assertNull(verify.pod(VerifyMocks.checksPod()), "the kubelet would try the pull again");
    }

    /** Only the kubelet knows that it waits for the second image: the first check ran long ago. */
    @Test
    void theImageOfTheSecondCheckCountsTooAndTheFirstResultIsKept() {
        verify.checkPrints(0, "TEST-first\n");

        VerifyRun run = runOf(VerifyMocks.exited(0, 0), withoutImage(1, "ErrImagePull"));

        assertTrue(run.imageUnavailable());
        assertEquals(2, run.checks().size());
        assertEquals(0, run.checks().get(0).exitCode());
        assertEquals(List.of("TEST-first"), run.checks().get(0).tail());
        assertNull(run.checks().get(1).exitCode());
    }

    @Test
    void aRegistryThatDoesNotAnswerIsImageUnavailable() {
        assertTrue(runOf(VerifyMocks.exited(0, 0), VerifyMocks.notYet(1)).imageUnavailable());
    }

    @Test
    void aContainerThatCannotBeMadeIsNot() {
        VerifyRun run = runOf(withoutImage(0, "CreateContainerConfigError"), VerifyMocks.notYet(1));

        assertFalse(run.imageUnavailable());
        assertNull(run.checks().getFirst().exitCode());
    }

    /** Its first check ran, so only the kubelet's word for this one says that nothing more will come. */
    @Test
    void aSecondCheckWhoseContainerCannotBeMadeEndsTheVerifyBeforeItsTimeLimit() {
        VerifyRun run = runOf(VerifyMocks.exited(0, 0), withoutImage(1, "CreateContainerConfigError"));

        assertFalse(run.timedOut());
        assertFalse(run.imageUnavailable());
        assertEquals(2, run.checks().size());
        assertEquals(0, run.checks().get(0).exitCode());
        assertNull(run.checks().get(1).exitCode());
    }

    @Test
    void aCheckThatRanAndFailedIsNot() {
        CompletableFuture<VerifyRun> verifying = verify.verifying(VerifyMocks.spec("TEST-one", "TEST-two"), () -> true);
        verify.prepares(VerifyMocks.HEAD);
        verify.checksAre(VerifyMocks.Phase.FAILED, VerifyMocks.exited(0, 127), withoutImage(1, "PodInitializing"));

        VerifyRun run = VerifyMocks.resultOf(verifying);

        assertFalse(run.imageUnavailable());
        assertEquals(127, run.checks().getFirst().exitCode());
    }

    /** The seal has the publisher's image, which an operator of the cluster repairs and no tool block names. */
    @Test
    void theImageOfTheSealIsNot() {
        CompletableFuture<VerifyRun> verifying = verify.verifying(VerifyMocks.spec("TEST-one"), () -> true);
        verify.prepares(VerifyMocks.HEAD);
        verify.units.setStatus(VerifyMocks.checksPod(), new MockUnits.Status("Pending", null,
                List.of(MockUnits.waiting(PodSupport.SEAL, "ImagePullBackOff")), List.of(VerifyMocks.notYet(0))));

        assertFalse(VerifyMocks.resultOf(verifying).imageUnavailable());
    }

    /** An image that only this worker has is on no node, so here every image comes from a registry. */
    @Test
    void aClusterHasNoImagesOfOneWorker() {
        assertEquals(Optional.empty(), verify.units.runtime().localImages());
    }
}
