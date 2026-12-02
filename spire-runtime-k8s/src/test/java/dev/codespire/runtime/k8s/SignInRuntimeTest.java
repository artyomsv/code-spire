package dev.codespire.runtime.k8s;

import static dev.codespire.runtime.k8s.SignInMocks.handle;
import static dev.codespire.runtime.k8s.SignInMocks.spec;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.RuntimeCallFailedException;
import dev.codespire.runtime.SignInRuntime;
import dev.codespire.runtime.SignInRuntime.Exit;
import dev.codespire.runtime.SignInStartFailed;
import dev.codespire.runtime.SignInStep;
import dev.codespire.secrets.SealedEnvelope;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** {@link KubernetesSignInRuntime} against the fabric8 mock API server ({@link SignInMocks}). */
@EnableKubernetesMockClient(crud = true)
class SignInRuntimeTest {

    KubernetesClient client;

    KubernetesMockServer server;

    private SignInMocks mocks;

    @BeforeEach
    void mocks() {
        mocks = new SignInMocks(client);
    }

    /** Review focus 2: a redelivered start, or a second worker, deletes nothing of the first. */
    @Test
    void aSecondStartForTheSameIdIsAlreadyClaimedAndTouchesNothing() {
        String unitId = "TEST-signin-claimed";
        Pod first = mocks.seed(unitId);
        mocks.markRunning(unitId);

        List<SignInStep> steps = new CopyOnWriteArrayList<>();
        SignInRuntime.AlreadyClaimed claimed = assertThrows(SignInRuntime.AlreadyClaimed.class,
                () -> mocks.runtime().start(spec(unitId), line -> { }, steps::add));

        assertTrue(steps.isEmpty(), "a start that lost the claim speaks for nothing: " + steps);
        assertEquals(handle(unitId), claimed.existing());
        assertTrue(claimed.existingIsRunning());
        assertEquals(first.getMetadata().getUid(), mocks.pod(unitId).getMetadata().getUid(), "the first pod stays");
        assertNotNull(mocks.policy(unitId), "the first pod's policy stays");
    }

    /** A step consumer that throws on the first step does not end the start: it still returns its handle. */
    @Test
    void aStepConsumerThatThrowsStillReturnsAHandle() throws Exception {
        String unitId = "TEST-signin-steps-throw";
        SignInMocks.allowLogs(server, unitId);
        List<SignInStep> offered = new CopyOnWriteArrayList<>();
        KubernetesSignInRuntime starter = mocks.runtime();
        CompletableFuture<SignInRuntime.Handle> starting = mocks.startInBackground(starter, unitId, step -> {
            offered.add(step);
            if (step == SignInStep.UNIT_CREATED) {
                throw new IllegalStateException("TEST broker down");
            }
        });
        mocks.markRunning(unitId);

        assertEquals(handle(unitId), starting.get(30, TimeUnit.SECONDS));
        assertEquals(SignInStep.UNIT_CREATED, offered.getFirst(), offered.toString());
        assertEquals(SignInStep.WAITING_FOR_CODE, offered.getLast(), offered.toString());
        starter.destroy(handle(unitId));
    }

    @Test
    void aPolicyThatCannotBeCreatedLeavesNoPod() {
        String unitId = "TEST-signin-no-policy";
        server.expect().post().withPath(SignInMocks.policiesPath()).andReturn(403, SignInMocks.forbidden()).always();

        SignInStartFailed failed = assertThrows(SignInStartFailed.class,
                () -> mocks.runtime().start(spec(unitId), line -> { }, step -> { }));

        assertEquals(SignInStartFailed.UNIT_FAILED, failed.reason());
        assertTrue(failed.getMessage().endsWith("the API server answered 403 (Forbidden)"), failed.getMessage());
        assertFalse(failed.getMessage().contains("TEST-raw-reply"), failed.getMessage());
        assertNull(mocks.pod(unitId));
    }

    @Test
    void aPodThatNeverStartsLeavesNothing() {
        String unitId = "TEST-signin-never-starts";

        SignInStartFailed failed = assertThrows(SignInStartFailed.class,
                () -> mocks.runtime().start(spec(unitId), line -> { }, step -> { }));

        assertEquals(SignInStartFailed.START_WINDOW_SPENT, failed.reason());
        assertTrue(failed.getMessage().contains("did not start within"), failed.getMessage());
        assertNull(mocks.pod(unitId));
        assertNull(mocks.policy(unitId));
        assertFalse(SignInMocks.isFollowing(unitId));
    }

    /** Review focus 4: a cancel while the image is still pulled leaves no pod, no policy and no follower. */
    @Test
    void aPodDeletedWhileStartWaitsLeavesNothing() {
        String unitId = "TEST-signin-cancelled-early";
        CompletableFuture<SignInRuntime.Handle> starting = mocks.startInBackground(mocks.runtime(), unitId);
        new MockUnits(client).awaitPod(SignInNames.pod(unitId));

        mocks.runtime().cancel(handle(unitId));

        ExecutionException failed = assertThrows(ExecutionException.class, () -> starting.get(30, TimeUnit.SECONDS));
        RuntimeCallFailedException cause = assertInstanceOf(RuntimeCallFailedException.class, failed.getCause());
        assertTrue(cause.getMessage().contains("is gone before its command started"), cause.getMessage());
        assertNull(mocks.pod(unitId));
        assertNull(mocks.policy(unitId));
        assertFalse(SignInMocks.isFollowing(unitId));
    }

    /**
     * Review focus 1: a restarted worker holds no key. The same courier line opens for the runtime that started the
     * sign-in, so the empty answer is the missing key and not a bad line.
     */
    @Test
    void aNewRuntimeInstanceHasNoKeySoResultIsEmpty() throws Exception {
        String unitId = "TEST-signin-restarted-worker";
        KubernetesSignInRuntime starter = mocks.runtime();
        SignInMocks.allowLogs(server, unitId);
        CompletableFuture<SignInRuntime.Handle> starting = mocks.startInBackground(starter, unitId);
        mocks.markRunning(unitId);
        SignInRuntime.Handle started = starting.get(30, TimeUnit.SECONDS);
        byte[] plain = "TEST-credential".getBytes(StandardCharsets.UTF_8);
        String line = SealedEnvelope.seal(plain, SealedEnvelope.decodePublicKey(mocks.publicKeyOf(unitId)));
        server.expect().get().withPath(SignInMocks.courierLogPath(unitId))
                .andReturn(200, "TEST-jvm-warning\n" + line + "\n").always();
        mocks.markEnded(unitId, 0, 0);

        assertTrue(mocks.runtime().result(handle(unitId), SignInMocks.RESULT_PATH).isEmpty());
        assertArrayEquals(plain, starter.result(started, SignInMocks.RESULT_PATH).orElseThrow());
    }

    @Test
    void aRestartedCourierIsAFaultAndNoResult() throws Exception {
        String unitId = "TEST-signin-courier-restarted";
        KubernetesSignInRuntime starter = mocks.runtime();
        SignInMocks.allowLogs(server, unitId);
        CompletableFuture<SignInRuntime.Handle> starting = mocks.startInBackground(starter, unitId);
        mocks.markRunning(unitId);
        SignInRuntime.Handle started = starting.get(30, TimeUnit.SECONDS);
        server.expect().get().withPath(SignInMocks.courierLogPath(unitId))
                .andReturn(200, SealedEnvelope.NONE + "\n").always();
        mocks.markEnded(unitId, 0, 1);

        RuntimeCallFailedException failed = assertThrows(RuntimeCallFailedException.class,
                () -> starter.result(started, SignInMocks.RESULT_PATH));

        assertTrue(failed.getMessage().startsWith(SignInWatch.COURIER_RESTARTED), failed.getMessage());
    }

    @Test
    void aNewRuntimeInstanceStillDiscoversAndDestroysThePod() throws InterruptedException {
        String unitId = "TEST-signin-orphan";
        Pod seeded = mocks.seed(unitId);
        SignInMocks.waitPast(seeded.getMetadata().getCreationTimestamp());
        KubernetesSignInRuntime fresh = mocks.runtime();

        assertEquals(List.of(handle(unitId)), fresh.discover(Duration.ZERO));
        assertTrue(fresh.destroy(handle(unitId)));

        assertNull(mocks.pod(unitId));
        assertNull(mocks.policy(unitId));
    }

    @Test
    void discoverSkipsYoungPods() throws InterruptedException {
        Pod old = mocks.seed("TEST-signin-old");
        SignInMocks.waitPast(old.getMetadata().getCreationTimestamp());
        Pod young = mocks.seed("TEST-signin-young");
        Instant youngCreated = Instant.parse(young.getMetadata().getCreationTimestamp());
        Clock anHourLater = Clock.fixed(youngCreated.plus(Duration.ofHours(1)), ZoneOffset.UTC);

        KubernetesSignInRuntime runtime = new KubernetesSignInRuntime(client, MockUnits.shortConfig(), anHourLater);

        assertEquals(List.of(handle("TEST-signin-old")), runtime.discover(Duration.ofHours(1)));
        assertEquals(handle("TEST-signin-young"), runtime.find("TEST-signin-young").orElseThrow());
    }

    /** A stopping worker's removal: the pod and its policy go at once. */
    @Test
    void removeNowDeletesThePodAndItsPolicy() {
        String unitId = "TEST-signin-removed-now";
        mocks.seed(unitId);

        mocks.runtime().removeNow(handle(unitId));

        assertNull(mocks.pod(unitId));
        assertNull(mocks.policy(unitId));
    }

    /** Inside a 30 s grace period: a pod the API server keeps is left to the sweep, never waited for. */
    @Test
    void removeNowDoesNotWaitForAPodThatStays() {
        String unitId = "TEST-signin-remove-refused";
        mocks.seed(unitId);
        server.expect().delete().withPath(SignInMocks.podPath(unitId)).andReturn(403, SignInMocks.forbidden())
                .always();
        long started = System.nanoTime();

        mocks.runtime().removeNow(handle(unitId));

        Duration took = Duration.ofNanos(System.nanoTime() - started);
        assertTrue(took.compareTo(KubernetesSignInRuntime.DESTROY_WAIT.dividedBy(3)) < 0, took.toString());
        assertNotNull(mocks.pod(unitId));
    }

    @Test
    void destroyIsTrueOnlyWhenThePodIsGone() {
        String unitId = "TEST-signin-undeletable";
        mocks.seed(unitId);
        server.expect().delete().withPath(SignInMocks.podPath(unitId)).andReturn(403, SignInMocks.forbidden())
                .always();

        assertFalse(mocks.runtime().destroy(handle(unitId)));
        assertNotNull(mocks.pod(unitId));
    }

    @Test
    void aWaitOnADeletedPodIsUnobservable() {
        Exit exit = mocks.runtime().awaitExit(handle("TEST-signin-gone"), Duration.ofSeconds(30));

        Exit.Unobservable unobservable = assertInstanceOf(Exit.Unobservable.class, exit);
        assertTrue(unobservable.detail().endsWith("is gone"), unobservable.detail());
    }

    @Test
    void aWaitThatRunsOutIsStillRunning() {
        String unitId = "TEST-signin-waiting";
        mocks.seed(unitId);
        mocks.markRunning(unitId);

        assertInstanceOf(Exit.StillRunning.class, mocks.runtime().awaitExit(handle(unitId), Duration.ofSeconds(1)));
    }

    @Test
    void anApiFailureCarriesCodeAndReasonOnly() {
        String unitId = "TEST-signin-unreadable";
        server.expect().get().withPath(SignInMocks.podPath(unitId)).andReturn(403, SignInMocks.forbidden()).always();

        Exit exit = mocks.runtime().awaitExit(handle(unitId), Duration.ofSeconds(1));

        Exit.Unobservable unobservable = assertInstanceOf(Exit.Unobservable.class, exit);
        assertTrue(unobservable.detail().endsWith("the API server answered 403 (Forbidden)"), unobservable.detail());
        assertFalse(unobservable.detail().contains("TEST-raw-reply"), unobservable.detail());
        assertFalse(unobservable.detail().contains("http"), unobservable.detail());
    }

    @Test
    void onlyOneResultLineCounts() {
        String line = SealedEnvelope.PREFIX + "TEST";

        assertEquals(line, SignInWatch.onlyResultLine(List.of("TEST-jvm-warning", line)).orElseThrow());
        assertTrue(SignInWatch.onlyResultLine(List.of(line, SealedEnvelope.NONE)).isEmpty());
        assertTrue(SignInWatch.onlyResultLine(List.of("TEST-jvm-warning")).isEmpty());
    }
}
