package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.VerifyRun;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A verify of a parked build on the mock API server: what its two pods observed becomes the verify's result. The same
 * cases as the Docker arm's verify, since the run worker reads both results alike.
 */
@EnableKubernetesMockClient(crud = true)
class VerifyUnitsTest {
    KubernetesClient client;
    KubernetesMockServer server;

    private VerifyMocks verify;

    @BeforeEach
    void aParkedBuild() {
        new HeldMocks(client).seedParked(VerifyMocks.RUN);
        verify = new VerifyMocks(client, server);
    }

    private static List<Integer> exits(VerifyRun run) {
        return run.checks().stream().map(VerifyRun.Check::exitCode).toList();
    }

    @Test
    void everyCheckRunsInOrderOnThePreparedHeadAndLeavesItsTail() {
        verify.checkPrints(0, "TEST-first\n");
        verify.checkPrints(1, "TEST-second-a\nTEST-second-b\n");
        CompletableFuture<VerifyRun> verifying = verify.verifying(VerifyMocks.spec("TEST-one", "TEST-two"), () -> true);
        verify.prepares(VerifyMocks.HEAD);
        verify.checksAre(VerifyMocks.Phase.SUCCEEDED, VerifyMocks.exited(0, 0), VerifyMocks.exited(1, 0));

        VerifyRun run = VerifyMocks.resultOf(verifying);

        assertEquals(VerifyRun.Prepare.PREPARED, run.prepare());
        assertEquals(VerifyMocks.HEAD, run.preparedHead());
        assertEquals(List.of(0, 0), exits(run));
        assertEquals(List.of("TEST-first"), run.checks().get(0).tail());
        assertEquals(List.of("TEST-second-a", "TEST-second-b"), run.checks().get(1).tail());
        assertFalse(run.timedOut());
    }

    /** The checks run the agent's code, and the prepare credential can push. */
    @Test
    void noCheckPodExistsWhileThePrepareCredentialItsPodOrItsPolicyDoes() {
        CompletableFuture<VerifyRun> verifying = verify.verifying(VerifyMocks.spec("TEST-one"), () -> true);
        verify.units.awaitPod(VerifyMocks.preparePod());
        assertNotNull(verify.secret(), "the prepare pod needs its credential");
        assertNull(verify.pod(VerifyMocks.checksPod()), "a check pod beside the prepare credential");
        verify.prepares(VerifyMocks.HEAD);

        verify.units.awaitPod(VerifyMocks.checksPod());

        assertNull(verify.secret(), "the credential that can push is beside the agent's code");
        assertNull(verify.pod(VerifyMocks.preparePod()));
        assertFalse(verify.left().contains("NetworkPolicy/" + VerifyNames.policyOf(VerifyMocks.preparePod())),
                verify.left().toString());
        verify.checksAre(VerifyMocks.Phase.SUCCEEDED, VerifyMocks.exited(0, 0));
        assertEquals(List.of(0), exits(VerifyMocks.resultOf(verifying)));
    }

    @Test
    void theFirstCheckThatFailsEndsTheVerifyWithItsOwnExitCode() {
        verify.checkPrints(1, "TEST-assertion failed\n");
        CompletableFuture<VerifyRun> verifying =
                verify.verifying(VerifyMocks.spec("TEST-one", "TEST-two", "TEST-three"), () -> true);
        verify.prepares(VerifyMocks.HEAD);
        verify.checksAre(VerifyMocks.Phase.FAILED, VerifyMocks.exited(0, 0), VerifyMocks.exited(1, 2),
                VerifyMocks.notYet(2));

        VerifyRun run = VerifyMocks.resultOf(verifying);

        assertEquals(List.of(0, 2), exits(run), "the third check never ran");
        assertEquals(List.of("TEST-assertion failed"), run.checks().get(1).tail());
        assertFalse(run.timedOut());
    }

    @Test
    void aMissingCheckpointRunsNoCheck() {
        CompletableFuture<VerifyRun> verifying = verify.verifying(VerifyMocks.spec("TEST-one"), () -> true);
        verify.prepareEnds(VerifyUnits.CHECKPOINT_MISSING);

        VerifyRun run = VerifyMocks.resultOf(verifying);

        assertEquals(VerifyRun.Prepare.CHECKPOINT_MISSING, run.prepare());
        assertEquals(List.of(), run.checks());
        assertNull(verify.pod(VerifyMocks.checksPod()));
        assertNull(verify.secret(), "the credential outlived the pod that used it");
    }

    @Test
    void aPrepareThatFailsRunsNoCheckAndIsNoTimeout() {
        CompletableFuture<VerifyRun> verifying = verify.verifying(VerifyMocks.spec("TEST-one"), () -> true);
        // It printed a head and then failed: only an exit of 0 makes that head a prepared one.
        verify.preparePrints("{\"event\":\"prepared\",\"head\":\"" + VerifyMocks.HEAD + "\"}\n");
        verify.prepareEnds(1);

        VerifyRun run = VerifyMocks.resultOf(verifying);

        assertEquals(VerifyRun.Prepare.FAILED, run.prepare());
        assertFalse(run.timedOut());
        assertNull(verify.pod(VerifyMocks.checksPod()));
    }

    private void prepareRuns() {
        verify.units.setStatus(VerifyMocks.preparePod(), new MockUnits.Status("Running", null,
                List.of(MockUnits.ended(PodSupport.SEAL, 0)), List.of(MockUnits.started(VerifyNames.PREPARE))));
    }

    @Test
    void theTimeLimitDuringPrepareIsATimeoutWithNoCheckAndNoCredentialLeft() {
        CompletableFuture<VerifyRun> verifying = verify.verifying(
                VerifyMocks.spec(VerifyMocks.ATTEMPT, Duration.ofSeconds(5), "TEST-one"), () -> true);
        prepareRuns();

        VerifyRun run = VerifyMocks.resultOf(verifying);

        assertEquals(VerifyRun.Prepare.FAILED, run.prepare());
        assertTrue(run.timedOut());
        assertNull(verify.secret(), "the credential outlived a prepare that was stopped");
        assertNull(verify.pod(VerifyMocks.preparePod()));
        assertNull(verify.pod(VerifyMocks.checksPod()));
    }

    @Test
    void aStopDuringPrepareRunsNoCheckAndLeavesNoCredential() {
        AtomicBoolean mayContinue = new AtomicBoolean(true);
        CompletableFuture<VerifyRun> verifying = verify.verifying(VerifyMocks.spec("TEST-one"), mayContinue::get);
        prepareRuns();
        mayContinue.set(false);

        VerifyRun run = VerifyMocks.resultOf(verifying);

        assertEquals(VerifyRun.Prepare.FAILED, run.prepare());
        assertFalse(run.timedOut());
        assertNull(verify.secret(), "the credential outlived a prepare that was stopped");
        assertNull(verify.pod(VerifyMocks.preparePod()));
        assertNull(verify.pod(VerifyMocks.checksPod()));
    }

    /** Only a full sha is a head: the checks vouch for exactly that tree. */
    @Test
    void aPrepareThatReportsNoFullHeadRunsNoCheck() {
        CompletableFuture<VerifyRun> verifying = verify.verifying(VerifyMocks.spec("TEST-one"), () -> true);
        verify.prepares("abc123");

        assertEquals(VerifyRun.Prepare.FAILED, VerifyMocks.resultOf(verifying).prepare());
        assertNull(verify.pod(VerifyMocks.checksPod()));
    }

    @Test
    void aPrepareSealThatFailsIsCouldNotRunAndNoTimeout() {
        CompletableFuture<VerifyRun> verifying = verify.verifying(VerifyMocks.spec("TEST-one"), () -> true);
        verify.units.setStatus(VerifyMocks.preparePod(), new MockUnits.Status("Failed", null,
                List.of(MockUnits.ended(PodSupport.SEAL, UnitStart.SEAL_NOT_SEALED)), List.of()));

        VerifyRun run = VerifyMocks.resultOf(verifying);

        assertEquals(VerifyRun.Prepare.FAILED, run.prepare());
        assertFalse(run.timedOut());
    }

    /** The check that ran at the limit has no exit code: the code of its kill says nothing of the check. */
    @Test
    void theTimeLimitEndsARunningCheckWithNoExitCodeAndItsTail() {
        verify.checkPrints(0, "TEST-still-working\n");
        CompletableFuture<VerifyRun> verifying = verify.verifying(
                VerifyMocks.spec(VerifyMocks.ATTEMPT, Duration.ofSeconds(10), "TEST-sleeps", "TEST-never"), () -> true);
        verify.prepares(VerifyMocks.HEAD);
        verify.checksAre(VerifyMocks.Phase.RUNNING, VerifyMocks.running(0), VerifyMocks.notYet(1));

        VerifyRun run = VerifyMocks.resultOf(verifying);

        assertTrue(run.timedOut());
        assertEquals(1, run.checks().size(), "the second check never ran");
        assertNull(run.checks().getFirst().exitCode());
        assertEquals(List.of("TEST-still-working"), run.checks().getFirst().tail());
        assertNull(verify.pod(VerifyMocks.checksPod()), "a check went on after the time limit");
    }

    /** The pod's own deadline is the same limit, kept by the kubelet: its 137 is the kill, not the check. */
    @Test
    void aPodPastItsOwnDeadlineIsATimeoutAndItsKilledCheckHasNoExitCode() {
        CompletableFuture<VerifyRun> verifying = verify.verifying(VerifyMocks.spec("TEST-one", "TEST-two"), () -> true);
        verify.prepares(VerifyMocks.HEAD);
        verify.checksAre(VerifyMocks.Phase.PAST_ITS_DEADLINE, VerifyMocks.exited(0, 0),
                VerifyMocks.exited(1, UnitOutcome.KILLED_BY_SIGKILL));

        VerifyRun run = VerifyMocks.resultOf(verifying);

        assertTrue(run.timedOut());
        assertEquals(Arrays.asList(0, null), exits(run));
    }

    /** An eviction, a drained node, a preemption: the check did not fail, so its kill is no verdict about the code. */
    @Test
    void aCheckThatTheClusterKilledHasNoExitCodeAndIsNoTimeout() {
        CompletableFuture<VerifyRun> verifying = verify.verifying(VerifyMocks.spec("TEST-one", "TEST-two"), () -> true);
        verify.prepares(VerifyMocks.HEAD);
        verify.checksAre(new VerifyMocks.Phase("Failed", "Evicted"), VerifyMocks.exited(0, 0),
                VerifyMocks.exited(1, UnitOutcome.KILLED_BY_SIGKILL));

        VerifyRun run = VerifyMocks.resultOf(verifying);

        assertEquals(Arrays.asList(0, null), exits(run), "an eviction was reported as a failed check");
        assertFalse(run.timedOut());
    }

    /** The check ended by itself before the cluster took the pod: its own code is the result. */
    @Test
    void aCheckThatFailedByItselfKeepsItsCodeInAPodTheClusterTookAway() {
        CompletableFuture<VerifyRun> verifying = verify.verifying(VerifyMocks.spec("TEST-one", "TEST-two"), () -> true);
        verify.prepares(VerifyMocks.HEAD);
        verify.checksAre(new VerifyMocks.Phase("Failed", "Evicted"), VerifyMocks.exited(0, 2), VerifyMocks.notYet(1));

        assertEquals(List.of(2), exits(VerifyMocks.resultOf(verifying)));
    }

    /** A build that was revoked while its checks ran: what had ended is returned, and the pod is stopped. */
    @Test
    void aStopReturnsTheChecksThatEndedAndStopsThePod() {
        AtomicBoolean mayContinue = new AtomicBoolean(true);
        CompletableFuture<VerifyRun> verifying =
                verify.verifying(VerifyMocks.spec("TEST-one", "TEST-two"), mayContinue::get);
        verify.prepares(VerifyMocks.HEAD);
        verify.checksAre(VerifyMocks.Phase.RUNNING, VerifyMocks.exited(0, 0), VerifyMocks.running(1));
        mayContinue.set(false);

        VerifyRun run = VerifyMocks.resultOf(verifying);

        assertEquals(List.of(0), exits(run), "the check that was running is not reported");
        assertFalse(run.timedOut());
        assertNull(verify.pod(VerifyMocks.checksPod()));
    }

    /** A pod that no node can take never reaches its own deadline, which counts from its start. */
    @Test
    void aCheckPodThatNeverStartsIsNamedLongBeforeTheTimeLimit() {
        long began = System.nanoTime();
        CompletableFuture<VerifyRun> verifying = verify.verifying(
                VerifyMocks.spec(VerifyMocks.ATTEMPT, Duration.ofMinutes(30), "TEST-one"), () -> true);
        verify.prepares(VerifyMocks.HEAD);

        VerifyRun run = VerifyMocks.resultOf(verifying);

        assertEquals(Collections.singletonList(null), exits(run));
        assertFalse(run.timedOut(), "a pod that cannot start is no slow check");
        assertTrue(Duration.ofNanos(System.nanoTime() - began).toSeconds() < 60, "it waited for the time limit");
    }

    /** A check pod whose seal failed ran nothing: could not run, never passed. */
    @Test
    void aCheckPodWhoseSealFailedRanNothing() {
        CompletableFuture<VerifyRun> verifying = verify.verifying(VerifyMocks.spec("TEST-one"), () -> true);
        verify.prepares(VerifyMocks.HEAD);
        verify.units.setStatus(VerifyMocks.checksPod(), new MockUnits.Status("Failed", null,
                List.of(MockUnits.ended(PodSupport.SEAL, UnitStart.SEAL_NOT_SEALED)),
                List.of(VerifyMocks.notYet(0))));

        VerifyRun run = VerifyMocks.resultOf(verifying);

        assertEquals(Collections.singletonList(null), exits(run));
        assertEquals(List.of(), run.checks().getFirst().tail());
        assertFalse(run.timedOut());
    }
}
