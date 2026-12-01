package dev.codespire.runtime.k8s;

import static dev.codespire.runtime.k8s.MockUnits.ended;
import static dev.codespire.runtime.k8s.MockUnits.started;
import static dev.codespire.runtime.k8s.SignInMocks.spec;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.RuntimeCallFailedException;
import dev.codespire.runtime.SignInRuntime;
import dev.codespire.runtime.SignInStartFailed;
import io.fabric8.kubernetes.api.model.ContainerStatus;
import io.fabric8.kubernetes.api.model.ContainerStatusBuilder;
import io.fabric8.kubernetes.api.model.DeleteOptions;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import io.fabric8.kubernetes.client.utils.KubernetesSerialization;
import io.fabric8.mockwebserver.http.RecordedRequest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** How a sign-in start fails, and what its cleanup touches, against the fabric8 mock API server. */
@EnableKubernetesMockClient(crud = true)
class SignInStartTest {

    private static final KubernetesSerialization JSON = new KubernetesSerialization();

    KubernetesClient client;

    KubernetesMockServer server;

    private SignInMocks mocks;

    @BeforeEach
    void mocks() {
        mocks = new SignInMocks(client);
    }

    /**
     * Task 3 minor 1: the cleanup deletes the pod and the policy this start created, by their uids. The mock server
     * consumes a create's body, so the pod's uid is read while the start waits; a delete's body is kept.
     */
    @Test
    void theStartCleanupDeletesWithTheCreatedUidsAsPreconditions() throws InterruptedException {
        String unitId = "TEST-signin-cleanup-uid";
        CompletableFuture<SignInRuntime.Handle> starting = mocks.startInBackground(mocks.runtime(), unitId);
        new MockUnits(client).awaitPod(SignInNames.pod(unitId));
        String podUid = mocks.pod(unitId).getMetadata().getUid();

        ExecutionException failed = assertThrows(ExecutionException.class, () -> starting.get(30, TimeUnit.SECONDS));

        assertInstanceOf(SignInStartFailed.class, failed.getCause());
        assertNotNull(podUid);
        List<RecordedRequest> requests = requests();
        DeleteOptions pod = JSON.unmarshal(only(requests, "DELETE", SignInMocks.podPath(unitId)).getUtf8Body(),
                DeleteOptions.class);
        assertEquals(podUid, pod.getPreconditions().getUid());
        assertEquals(0L, pod.getGracePeriodSeconds());
        DeleteOptions policy = JSON.unmarshal(only(requests, "DELETE",
                SignInMocks.policiesPath() + "/" + SignInNames.pod(unitId)).getUtf8Body(), DeleteOptions.class);
        assertNotNull(policy.getPreconditions().getUid());
        assertNull(mocks.pod(unitId));
    }

    /** Task 3 minor 1: a pod of the same name with another uid belongs to another start; it is not adopted. */
    @Test
    void aSameNamePodOfAnotherStartFailsTheStart() {
        String unitId = "TEST-signin-replaced";
        Pod foreign = new PodBuilder(SignInPod.of(spec(unitId), MockUnits.shortConfig(), "TEST-other-key"))
                .editMetadata().withUid("TEST-other-uid").endMetadata()
                .withNewStatus().withPhase("Running")
                .withInitContainerStatuses(ended(SignInPod.SEAL, 0), started(SignInPod.COURIER))
                .withContainerStatuses(started(SignInPod.SIGN_IN))
                .endStatus().build();
        server.expect().get().withPath(SignInMocks.podPath(unitId)).andReturn(200, foreign).always();
        server.expect().delete().withPath(SignInMocks.podPath(unitId)).andReturn(409, new StatusBuilder().withCode(409)
                .withReason("Conflict").withMessage("TEST-raw-reply").build()).always();

        RuntimeCallFailedException failed = assertThrows(RuntimeCallFailedException.class,
                () -> mocks.runtime().start(spec(unitId), line -> { }, step -> { }));

        assertTrue(failed.getMessage().startsWith(SignInWatch.REPLACED), failed.getMessage());
        assertFalse(SignInMocks.isFollowing(unitId));
    }

    /** Final review minor 1: an image that cannot be pulled fails the start at once, not at its limit. */
    @Test
    void anImageThatCannotBePulledFailsTheStartAtOnce() {
        String unitId = "TEST-signin-no-image";
        KubernetesSignInRuntime runtime = new KubernetesSignInRuntime(client, PodFixtures.CONFIG);
        CompletableFuture<SignInRuntime.Handle> starting = mocks.startInBackground(runtime, unitId);
        ContainerStatus unpullable = new ContainerStatusBuilder().withName(SignInPod.SIGN_IN)
                .withImage("TEST-agent:TEST")
                .withNewState().withNewWaiting().withReason("ErrImagePull").endWaiting().endState().build();

        new MockUnits(client).setStatus(SignInNames.pod(unitId), new MockUnits.Status("Pending", null,
                List.of(ended(SignInPod.SEAL, 0), started(SignInPod.COURIER)), List.of(unpullable)));

        ExecutionException failed = assertThrows(ExecutionException.class, () -> starting.get(20, TimeUnit.SECONDS));
        SignInStartFailed cause = assertInstanceOf(SignInStartFailed.class, failed.getCause());
        assertEquals(SignInStartFailed.IMAGE_UNAVAILABLE, cause.reason());
        assertTrue(cause.getMessage().startsWith(SignInWatch.IMAGE_UNAVAILABLE), cause.getMessage());
        assertNull(mocks.pod(unitId));
    }

    /** Task 3 minor 2: a log that cannot be opened fails the start by name; nothing is left behind. */
    @Test
    void aLogThatCannotBeFollowedFailsTheStartByName() {
        String unitId = "TEST-signin-no-log";
        server.expect().get().withPath(SignInMocks.logProbePath(unitId)).andReturn(403, SignInMocks.forbidden())
                .always();
        CompletableFuture<SignInRuntime.Handle> starting = mocks.startInBackground(mocks.runtime(), unitId);
        mocks.markRunning(unitId);

        ExecutionException failed = assertThrows(ExecutionException.class, () -> starting.get(30, TimeUnit.SECONDS));
        SignInStartFailed cause = assertInstanceOf(SignInStartFailed.class, failed.getCause());
        assertEquals(SignInStartFailed.UNIT_FAILED, cause.reason());
        assertTrue(cause.getMessage().startsWith("could not follow the log of the sign-in pod"), cause.getMessage());
        assertTrue(cause.getMessage().endsWith("the API server answered 403 (Forbidden)"), cause.getMessage());
        assertFalse(cause.getMessage().contains("TEST-raw-reply"), cause.getMessage());
        assertNull(mocks.pod(unitId));
        assertNull(mocks.policy(unitId));
        assertFalse(SignInMocks.isFollowing(unitId));
    }

    /**
     * Mole review of be393ab9: the start limit counts from the call. Creates that spend it all fail the start by name
     * and leave nothing, instead of waiting the whole limit again for the pod.
     */
    @Test
    void createsThatSpendTheStartLimitFailTheStart() {
        String unitId = "TEST-signin-slow-creates";
        Instant entry = Instant.now();
        AtomicInteger readings = new AtomicInteger();
        Clock slowCreates = new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return readings.getAndIncrement() == 0 ? entry : entry.plus(Duration.ofHours(1));
            }
        };
        KubernetesSignInRuntime runtime = new KubernetesSignInRuntime(client, MockUnits.shortConfig(), slowCreates);

        SignInStartFailed failed = assertThrows(SignInStartFailed.class,
                () -> runtime.start(spec(unitId), line -> { }, step -> { }));

        assertEquals(SignInStartFailed.START_WINDOW_SPENT, failed.reason());
        assertTrue(failed.getMessage().startsWith(KubernetesSignInRuntime.START_WINDOW_SPENT), failed.getMessage());
        assertNull(mocks.pod(unitId));
        assertNull(mocks.policy(unitId));
    }

    /** Final review minor 2: a start never waits past the time its caller gives it. */
    @Test
    void theStartLimitIsTheSmallestOfItsBounds() {
        assertEquals(Duration.ofSeconds(30),
                KubernetesSignInRuntime.startLimit(spec("TEST-a", Duration.ofSeconds(30)), PodFixtures.CONFIG));
        assertEquals(PodFixtures.CONFIG.unitStartTimeout().plus(PodFixtures.CONFIG.sealDeadline()),
                KubernetesSignInRuntime.startLimit(spec("TEST-a", Duration.ofMinutes(10)), PodFixtures.CONFIG));
    }

    private List<RecordedRequest> requests() throws InterruptedException {
        List<RecordedRequest> requests = new ArrayList<>();
        int received = server.getRequestCount();
        for (int index = 0; index < received; index++) {
            requests.add(server.takeRequest(1, TimeUnit.SECONDS));
        }
        return requests;
    }

    private static RecordedRequest only(List<RecordedRequest> requests, String method, String path) {
        List<RecordedRequest> matching = requests.stream()
                .filter(request -> method.equals(request.getMethod()) && path.equals(request.getPath())).toList();
        assertEquals(1, matching.size(), method + " " + path);
        return matching.getFirst();
    }
}
