package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.RunUnitSpec;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import java.net.HttpURLConnection;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

/** A policy of an earlier try that is still there, or still being deleted, when a late publisher is made. */
@EnableKubernetesMockClient(crud = true)
class LatePolicyTest {
    private static final String RUN = "TEST-run-late-policy";
    private static final String NAMESPACE = HeldMocks.NAMESPACE;
    private static final String POLICIES = "/apis/networking.k8s.io/v1/namespaces/" + NAMESPACE + "/networkpolicies";
    private static final Duration SHORT = Duration.ofSeconds(1);

    KubernetesClient client;
    KubernetesMockServer server;

    private LatePolicy policies(Duration wait) {
        return new LatePolicy(client, NAMESPACE, wait);
    }

    private static UnitContext unit(RunUnitSpec spec) {
        return new UnitContext(spec, MockUnits.shortConfig(), MockUnits.owner(RUN));
    }

    private static NetworkPolicy right(UnitContext unit, LatePublisher kind) {
        return UnitPolicies.late(unit, RUN, kind);
    }

    /** What an earlier worker left: here a policy that opens nothing. */
    private void seedOldPolicy(UnitContext unit, LatePublisher kind) {
        client.network().v1().networkPolicies().inNamespace(NAMESPACE).resource(new NetworkPolicyBuilder(right(unit, kind))
                .editSpec().withEgress(List.of()).endSpec().build()).create();
    }

    private NetworkPolicy stored(LatePublisher kind) {
        return client.network().v1().networkPolicies().inNamespace(NAMESPACE).withName(kind.policyName(RUN)).get();
    }

    private boolean isOld(LatePublisher kind) {
        NetworkPolicy policy = stored(kind);
        return policy.getSpec().getEgress() == null || policy.getSpec().getEgress().isEmpty();
    }

    private static Object conflict() {
        return new StatusBuilder().withCode(HttpURLConnection.HTTP_CONFLICT).withReason("AlreadyExists")
                .withMessage("TEST object is being deleted").build();
    }

    /** The first create, and then two while a finalizer holds the old policy. */
    @Test
    void aPolicyThatIsStillBeingDeletedIsWaitedFor() {
        UnitContext unit = unit(StoredUnits.permitted(RUN));
        seedOldPolicy(unit, LatePublisher.PERMITTED);
        server.expect().post().withPath(POLICIES).andReturn(HttpURLConnection.HTTP_CONFLICT, conflict()).times(3);

        policies(LatePolicy.RENEW_WAIT).open(unit, LatePublisher.PERMITTED);

        assertFalse(isOld(LatePublisher.PERMITTED), "the publisher has the rule of an earlier worker");
        assertEquals(right(unit, LatePublisher.PERMITTED).getSpec().getEgress().size(),
                stored(LatePublisher.PERMITTED).getSpec().getEgress().size());
    }

    /** Nothing would be tried otherwise, and the permit would end. */
    @Test
    void aPolicyThatStaysTooLongIsUsedAsItIs() {
        UnitContext unit = unit(StoredUnits.permitted(RUN));
        seedOldPolicy(unit, LatePublisher.PERMITTED);
        server.expect().delete().withPath(POLICIES + "/" + LatePublisher.PERMITTED.policyName(RUN))
                .andReturn(HttpURLConnection.HTTP_OK, new StatusBuilder().withStatus("Success").build()).always();
        server.expect().post().withPath(POLICIES).andReturn(HttpURLConnection.HTTP_CONFLICT, conflict()).always();

        assertDoesNotThrow(() -> policies(SHORT).open(unit, LatePublisher.PERMITTED));

        assertTrue(isOld(LatePublisher.PERMITTED));
    }

    /** The second gate follows the first at once, in one worker, so what is there is right. A delete could only lose time. */
    @Test
    void aGateKeepsThePolicyThatIsThere() {
        UnitContext unit = unit(TestUnits.held(RUN));
        seedOldPolicy(unit, LatePublisher.GATE);
        server.expect().post().withPath(POLICIES).andReturn(HttpURLConnection.HTTP_CONFLICT, conflict()).once();

        policies(SHORT).open(unit, LatePublisher.GATE);

        assertTrue(isOld(LatePublisher.GATE), "the policy was made again");
    }

    /** A push is made once: one whose policy is there may have pushed already. */
    @Test
    void aPushWhosePolicyIsThereIsRefusedAndThePolicyStays() {
        UnitContext unit = unit(TestUnits.held(RUN));
        seedOldPolicy(unit, LatePublisher.PUSH);
        server.expect().post().withPath(POLICIES).andReturn(HttpURLConnection.HTTP_CONFLICT, conflict()).once();

        KubernetesClientException refused = assertThrows(KubernetesClientException.class,
                () -> policies(SHORT).open(unit, LatePublisher.PUSH));

        assertEquals(HttpURLConnection.HTTP_CONFLICT, refused.getCode());
        assertTrue(isOld(LatePublisher.PUSH));
    }

    /** Another refusal is no policy that is there: waiting would not help. */
    @Test
    void aRefusedCreateIsNotWaitedFor() {
        server.expect().post().withPath(POLICIES).andReturn(HttpURLConnection.HTTP_FORBIDDEN,
                new StatusBuilder().withCode(HttpURLConnection.HTTP_FORBIDDEN).withReason("Forbidden").build()).once();

        KubernetesClientException refused = assertThrows(KubernetesClientException.class,
                () -> policies(SHORT).open(unit(StoredUnits.permitted(RUN)), LatePublisher.PERMITTED));

        assertNotEquals(HttpURLConnection.HTTP_CONFLICT, refused.getCode());
    }

    /**
     * A worker that stops interrupts the wait. A mark with no pod would read as "may have pushed", and the item would stop
     * although nothing was tried. The interrupt stays set: the next wait of the worker must end at once too.
     */
    @Test
    void aWorkerThatStopsDuringTheWaitLeavesAnUnmarkedPermitAndNoPublisher() throws Exception {
        new HeldMocks(client).seedParked(RUN);
        seedOldPolicy(unit(StoredUnits.permitted(RUN)), LatePublisher.PERMITTED);
        server.expect().post().withPath(POLICIES).andReturn(HttpURLConnection.HTTP_CONFLICT, conflict()).always();
        List<String> lines = new ArrayList<>();
        MockUnits units = new MockUnits(client);
        AtomicBoolean isStillInterrupted = new AtomicBoolean();
        FutureTask<Finalization> publishing = new FutureTask<>(() -> {
            Finalization end = units.runtime().publishHeld(MockUnits.handle(RUN), HeldMocks.BINDING,
                    UUID.fromString("00000000-0000-4000-8000-000000000005"), StoredUnits.permitted(RUN), lines::add, () -> true);
            isStillInterrupted.set(Thread.interrupted()); // Reads and clears it.
            return end;
        });
        Thread worker = new Thread(publishing, "TEST-worker");
        worker.start();
        awaitThePauseOf(worker);
        worker.interrupt();

        assertFalse(publishing.get(15, TimeUnit.SECONDS).salvaged(), "not final: the permit is tried again");

        assertTrue(isStillInterrupted.get(), "the wait swallowed the interrupt");
        assertNull(stored(LatePublisher.PERMITTED), "the wait had not begun");
        assertEquals(List.of(), lines, "nothing says how a publication ended");
        assertNull(units.anchorOf(RUN).getMetadata().getAnnotations().get(UnitNames.PERMIT_ANNOTATION));
        assertNull(client.pods().inNamespace(NAMESPACE).withName(UnitNames.publisherPod(RUN)).get());
    }

    /** In the pause itself: an interrupt during a request is handled by the client, and would prove nothing here. */
    private static void awaitThePauseOf(Thread worker) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!isInThePause(worker)) {
            assertTrue(System.nanoTime() < deadline, "the wait for the old policy did not begin");
            Thread.sleep(20);
        }
    }

    private static boolean isInThePause(Thread worker) {
        return Arrays.stream(worker.getStackTrace()).anyMatch(frame ->
                LatePolicy.class.getName().equals(frame.getClassName()) && "pause".equals(frame.getMethodName()));
    }
}
