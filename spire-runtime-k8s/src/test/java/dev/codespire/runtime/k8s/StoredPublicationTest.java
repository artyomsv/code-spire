package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.RuntimeCallFailedException;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A permit for a parked build whose disk was freed: the publisher reads the build store. On the mock API server. */
@EnableKubernetesMockClient(crud = true)
class StoredPublicationTest {
    private static final String RUN = "TEST-run-stored";
    private static final String NAMESPACE = HeldMocks.NAMESPACE;
    private static final UUID PERMIT = UUID.fromString("00000000-0000-4000-8000-000000000003");
    private static final String PUSHED = "{\"event\":\"pushed\",\"ref\":\"refs/heads/spire/TEST\",\"changed\":[]}";

    KubernetesClient client;
    KubernetesMockServer server;

    private MockUnits units;
    private final List<String> lines = new ArrayList<>();

    @BeforeEach
    void aParkedBuildWithoutItsDisk() {
        HeldMocks held = new HeldMocks(client);
        units = new MockUnits(client);
        held.seedParked(RUN);
        client.persistentVolumeClaims().inNamespace(NAMESPACE).withName(UnitNames.handoffClaim(RUN)).delete();
    }

    private Finalization publish(RunUnitSpec publication, BooleanSupplier mayStart) {
        return units.runtime().publishHeld(MockUnits.handle(RUN), HeldMocks.BINDING, PERMIT, publication, lines::add, mayStart);
    }

    private CompletableFuture<Finalization> publishing() {
        return CompletableFuture.supplyAsync(() -> publish(StoredUnits.permitted(RUN), () -> true));
    }

    private void publisherPrints(String log) {
        server.expect().get().withPath("/api/v1/namespaces/" + NAMESPACE + "/pods/" + UnitNames.publisherPod(RUN)
                + "/log?pretty=false&container=" + PublisherPod.PUBLISHER + "&limitBytes=" + FinishedLog.MAX_LATE_LOG_BYTES)
                .andReturn(200, log).always();
    }

    private void markEnded(int exit) {
        units.setStatus(UnitNames.publisherPod(RUN), new MockUnits.Status(exit == 0 ? "Succeeded" : "Failed", null,
                List.of(MockUnits.ended(PodSupport.SEAL, 0)), List.of(MockUnits.ended(PublisherPod.PUBLISHER, exit))));
    }

    private Pod pod() {
        return client.pods().inNamespace(NAMESPACE).withName(UnitNames.publisherPod(RUN)).get();
    }

    private String permitOnTheAnchor() {
        return units.anchorOf(RUN).getMetadata().getAnnotations().get(UnitNames.PERMIT_ANNOTATION);
    }

    private boolean said(String cause) {
        return lines.stream().anyMatch(line -> line.contains("\"cause\":\"" + cause + "\""));
    }

    @Test
    void aBuildWhoseClaimIsGoneIsPublishedFromTheStore() throws Exception {
        publisherPrints(PUSHED + "\n");
        CompletableFuture<Finalization> publishing = publishing();
        units.awaitPod(UnitNames.publisherPod(RUN));
        markEnded(0);

        assertTrue(publishing.get(30, TimeUnit.SECONDS).salvaged());
        assertEquals(List.of(PUSHED), lines);
    }

    private void thePodIsNotPlaced() {
        client.pods().inNamespace(NAMESPACE).withName(UnitNames.publisherPod(RUN)).editStatus(pod ->
                new PodBuilder(pod).withNewStatus().withPhase("Pending")
                        .addNewCondition().withType("PodScheduled").withStatus("False").withReason("Unschedulable")
                        .withMessage("0/3 nodes are available: 3 node(s) exceed max volume count.")
                        .endCondition().endStatus().build());
    }

    private void thePodCannotBeRemoved() {
        server.expect().delete().withPath("/api/v1/namespaces/" + NAMESPACE + "/pods/" + UnitNames.publisherPod(RUN))
                .andReturn(403, new StatusBuilder().withCode(403).withReason("Forbidden").build()).always();
    }

    /** The scheduler says "volume" for a full node too, and nothing here waits for the build's disk. */
    @Test
    void aPodThatIsNotPlacedLeavesThePermitFree() throws Exception {
        CompletableFuture<Finalization> publishing = publishing();
        units.awaitPod(UnitNames.publisherPod(RUN));
        thePodIsNotPlaced();

        assertFalse(publishing.get(60, TimeUnit.SECONDS).salvaged(), "not final: the permit is tried again");

        assertFalse(said(PublicationEnds.HANDOFF_LOST), lines.toString());
        assertNull(pod());
        assertNull(permitOnTheAnchor());
    }

    /** It may still be placed, and then it pushes: without its mark the next call would make a second one. */
    @Test
    void aPodThatIsNotPlacedAndCannotBeRemovedKeepsItsPermit() throws Exception {
        thePodCannotBeRemoved();
        CompletableFuture<Finalization> publishing = publishing();
        units.awaitPod(UnitNames.publisherPod(RUN));
        thePodIsNotPlaced();

        publishing.get(60, TimeUnit.SECONDS);

        assertTrue(said(PublicationEnds.UNKNOWN), lines.toString());
        assertNotNull(pod());
        assertEquals(PERMIT.toString(), permitOnTheAnchor());
    }

    /** The publisher says itself that the object is gone, and exits 3 before it pushes. */
    @Test
    void anObjectThatIsGoneIsAnEndThatIsKnown() throws Exception {
        String missing = PublicationEnds.failedLine("CHECKPOINT_MISSING", "TEST");
        publisherPrints(missing + "\n");
        CompletableFuture<Finalization> publishing = publishing();
        units.awaitPod(UnitNames.publisherPod(RUN));
        markEnded(3);

        assertTrue(publishing.get(30, TimeUnit.SECONDS).salvaged());
        assertEquals(List.of(missing), lines, "nothing says that it may have pushed");
    }

    // ---- a permit that goes back

    private Finalization endedWith(int exit) throws Exception {
        CompletableFuture<Finalization> publishing = publishing();
        units.awaitPod(UnitNames.publisherPod(RUN));
        markEnded(exit);
        return publishing.get(30, TimeUnit.SECONDS);
    }

    private void takeBack(UUID permit) {
        units.runtime().takeBackPermit(MockUnits.handle(RUN), HeldMocks.BINDING, permit);
    }

    @Test
    void aPermitThatGoesBackLeavesNothingAndTheSameDeliveryStartsANewPublisher() throws Exception {
        publisherPrints(PublicationEnds.failedLine("STORE_UNAVAILABLE", "TEST") + "\n");
        endedWith(1);
        assertTrue(units.runtime().takesBackPermits());

        takeBack(PERMIT);

        assertNull(pod());
        assertNull(permitOnTheAnchor());
        assertTrue(units.runtime().publicationHeld(MockUnits.handle(RUN)), "the hold stays");
        assertTrue(endedWith(0).salvaged(), "and there is a pod again");
        assertEquals(PERMIT.toString(), permitOnTheAnchor());
    }

    /** Seen live on 2026-12-24: the chart's store rule was corrected, and each new publisher still had the policy of the old one. */
    @Test
    void theNextPublisherGetsTheNetworkRuleOfTheWorkerThatMakesIt() throws Exception {
        publisherPrints(PublicationEnds.failedLine("STORE_UNAVAILABLE", "TEST") + "\n");
        endedWith(1);
        takeBack(PERMIT);
        NetworkPolicy right = policy();
        // What a worker with a wrong rule left: here a policy that opens nothing.
        client.network().v1().networkPolicies().inNamespace(NAMESPACE).resource(right).delete();
        client.network().v1().networkPolicies().inNamespace(NAMESPACE).resource(new NetworkPolicyBuilder(right)
                .editMetadata().withResourceVersion(null).withUid(null).endMetadata()
                .editSpec().withEgress(List.of()).endSpec().build()).create();

        endedWith(0);

        assertFalse(right.getSpec().getEgress().isEmpty());
        assertEquals(right.getSpec(), policy().getSpec());
    }

    private NetworkPolicy policy() {
        return client.network().v1().networkPolicies().inNamespace(NAMESPACE).withName(UnitNames.publisherPolicy(RUN)).get();
    }

    /** The mark of a permit whose publisher may still push must stay. */
    @Test
    void aPublisherThatHasNotEndedKeepsItsPermit() throws Exception {
        publisherPrints(PUSHED + "\n");
        CompletableFuture<Finalization> publishing = publishing();
        units.awaitPod(UnitNames.publisherPod(RUN));

        assertThrows(IllegalStateException.class, () -> takeBack(PERMIT));

        assertNotNull(pod());
        assertEquals(PERMIT.toString(), permitOnTheAnchor());
        markEnded(0);
        publishing.get(30, TimeUnit.SECONDS);
    }

    @Test
    void anotherPermitOrAnotherBindingTakesNothingBack() throws Exception {
        publisherPrints(PUSHED + "\n");
        endedWith(0);

        takeBack(UUID.fromString("00000000-0000-4000-8000-000000000004"));
        assertThrows(IllegalStateException.class, () -> units.runtime().takeBackPermit(MockUnits.handle(RUN),
                new PublicationKey("d".repeat(64)), PERMIT));

        assertNotNull(pod());
        assertEquals(PERMIT.toString(), permitOnTheAnchor());
    }

    /** The other order would leave a mark with no pod, and that reads as "may have pushed" for ever. */
    @Test
    void theMarkGoesBeforeThePod() throws Exception {
        publisherPrints(PUSHED + "\n");
        endedWith(0);
        thePodCannotBeRemoved();

        assertThrows(RuntimeCallFailedException.class, () -> takeBack(PERMIT));

        assertNotNull(pod());
        assertNull(permitOnTheAnchor());
    }

    /** What a worker asks when it cannot make a link: the pod of an earlier call is read to its end, and none is made. */
    @Test
    void aPublicationThatMayNotStartStillObservesThePodThatExists() throws Exception {
        publisherPrints(PUSHED + "\n");
        CompletableFuture<Finalization> first = publishing();
        units.awaitPod(UnitNames.publisherPod(RUN));
        markEnded(0);
        first.get(30, TimeUnit.SECONDS);
        String uid = pod().getMetadata().getUid();
        lines.clear();
        RunUnitSpec stored = StoredUnits.permitted(RUN);
        RunUnitSpec withoutALink = stored.withPublisher(new dev.codespire.runtime.ContainerSpec(stored.publisher().image(),
                stored.publisher().argv(), TestUnits.permitted(RUN).publisher().environment(), List.of()));

        assertTrue(publish(withoutALink, () -> false).salvaged());

        assertEquals(List.of(PUSHED), lines);
        assertEquals(uid, pod().getMetadata().getUid());
    }
}
