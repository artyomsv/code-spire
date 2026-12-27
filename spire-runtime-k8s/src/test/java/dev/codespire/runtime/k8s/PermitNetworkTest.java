package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.Finalization;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What a permit is left as, when its publisher's network policy is not there in time. On the mock API server. */
@EnableKubernetesMockClient(crud = true)
class PermitNetworkTest {
    private static final String RUN = "TEST-run-permit-network";
    private static final String NAMESPACE = HeldMocks.NAMESPACE;
    private static final UUID PERMIT = UUID.fromString("00000000-0000-4000-8000-000000000005");

    KubernetesClient client;
    KubernetesMockServer server;

    private MockUnits units;
    private final List<String> lines = new ArrayList<>();

    @BeforeEach
    void aParkedBuild() {
        new HeldMocks(client).seedParked(RUN);
        units = new MockUnits(client);
    }

    private Finalization publish(BooleanSupplier mayStart) {
        return units.runtime().publishHeld(MockUnits.handle(RUN), HeldMocks.BINDING, PERMIT, StoredUnits.permitted(RUN),
                lines::add, mayStart);
    }

    /** The policy of an earlier worker, which opens nothing, and which a network plugin holds. */
    private void seedAPolicyThatDoesNotGo() {
        UnitContext unit = new UnitContext(StoredUnits.permitted(RUN), MockUnits.shortConfig(), MockUnits.owner(RUN));
        client.network().v1().networkPolicies().inNamespace(NAMESPACE)
                .resource(new NetworkPolicyBuilder(UnitPolicies.late(unit, RUN, LatePublisher.PERMITTED))
                        .editMetadata().addToFinalizers("test.example/held").endMetadata()
                        .editSpec().withEgress(List.of()).endSpec().build()).create();
    }

    private NetworkPolicy policy() {
        return client.network().v1().networkPolicies().inNamespace(NAMESPACE)
                .withName(LatePublisher.PERMITTED.policyName(RUN)).get();
    }

    private String permitOnTheAnchor() {
        return units.anchorOf(RUN).getMetadata().getAnnotations().get(UnitNames.PERMIT_ANNOTATION);
    }

    private void assertNothingWasStarted() {
        assertNull(permitOnTheAnchor());
        assertNull(client.pods().inNamespace(NAMESPACE).withName(UnitNames.publisherPod(RUN)).get());
    }

    /**
     * The worker gives such a permit back and reports it, so another one comes. This takes the whole wait of production,
     * and shows with it that the runtime has a wait.
     */
    @Test
    void aPermitWhosePolicyIsNotReplacedInTimeIsGivenBackAndNotMarked() {
        seedAPolicyThatDoesNotGo();

        Finalization end = publish(() -> true);

        assertTrue(end.salvaged(), "an end that is not final keeps the permit until it expires, and then the item stops");
        assertEquals(1, lines.size(), lines.toString());
        assertTrue(lines.getFirst().contains("\"cause\":\"PUBLISHER_NOT_READY\""), "the store is not to blame: " + lines);
        assertTrue(lines.getFirst().contains("within 20 s"), lines.toString());
        assertNothingWasStarted();
        units.runtime().takeBackPermit(MockUnits.handle(RUN), HeldMocks.BINDING, PERMIT);
    }

    /** The item can be stopped during the wait. The first answer is old then, and a mark is not for a build that is revoked. */
    @Test
    void aBuildThatIsRevokedDuringTheWaitIsNotMarked() {
        List<String> marks = new ArrayList<>();
        BooleanSupplier onceOnly = () -> {
            marks.add(String.valueOf(permitOnTheAnchor()));
            return marks.size() == 1;
        };

        Finalization end = publish(onceOnly);

        assertFalse(end.salvaged());
        assertEquals(List.of("null", "null"), marks, "the second question came after the mark");
        assertNotNull(policy(), "the second question came before the network");
        assertTrue(lines.getFirst().contains(PublicationEnds.CANCELLED), lines.toString());
        assertNothingWasStarted();
    }

    /**
     * A worker that stops interrupts the wait. A mark with no pod would read as "may have pushed", and the item would stop
     * although nothing was tried. The interrupt stays set: the next wait of the worker must end at once too.
     */
    @Test
    void aWorkerThatStopsDuringTheWaitLeavesAnUnmarkedPermitAndNoPublisher() throws Exception {
        seedAPolicyThatDoesNotGo();
        AtomicBoolean isStillInterrupted = new AtomicBoolean();
        FutureTask<Finalization> publishing = new FutureTask<>(() -> {
            Finalization end = publish(() -> true);
            isStillInterrupted.set(Thread.interrupted()); // Reads and clears it.
            return end;
        });
        Thread worker = new Thread(publishing, "TEST-worker");
        worker.start();
        awaitThePauseOf(worker);
        worker.interrupt();

        assertFalse(publishing.get(15, TimeUnit.SECONDS).salvaged(), "not final: the permit is tried again");

        assertTrue(isStillInterrupted.get(), "the wait swallowed the interrupt");
        assertNotNull(policy().getMetadata().getDeletionTimestamp(), "the wait had not begun");
        assertEquals(List.of(), lines, "nothing says how a publication ended");
        assertNothingWasStarted();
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
