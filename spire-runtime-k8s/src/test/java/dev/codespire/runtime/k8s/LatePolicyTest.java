package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.RuntimeCallFailedException;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyEgressRule;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyPort;
import io.fabric8.kubernetes.client.ConfigBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientBuilder;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** A policy of an earlier try that is still there, or still being deleted, when a late publisher is made. */
@EnableKubernetesMockClient(crud = true)
class LatePolicyTest {
    private static final String RUN = "TEST-run-late-policy";
    private static final String NAMESPACE = HeldMocks.NAMESPACE;
    private static final String POLICIES = "/apis/networking.k8s.io/v1/namespaces/" + NAMESPACE + "/networkpolicies";
    private static final Duration SHORT = Duration.ofSeconds(3);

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
    private static NetworkPolicy wrong(UnitContext unit, LatePublisher kind) {
        return new NetworkPolicyBuilder(right(unit, kind)).editSpec().withEgress(List.of()).endSpec().build();
    }

    /** @return the uid that the server gave it */
    private String seed(NetworkPolicy policy) {
        return client.network().v1().networkPolicies().inNamespace(NAMESPACE).resource(policy).create().getMetadata().getUid();
    }

    /** A network plugin holds it: a delete marks it, and it stays. */
    private String seedHeldByAPlugin(NetworkPolicy policy) {
        return seed(new NetworkPolicyBuilder(policy).editMetadata().addToFinalizers("test.example/held").endMetadata().build());
    }

    private NetworkPolicy stored(LatePublisher kind) {
        return client.network().v1().networkPolicies().inNamespace(NAMESPACE).withName(kind.policyName(RUN)).get();
    }

    private String storedUid() {
        return stored(LatePublisher.PERMITTED).getMetadata().getUid();
    }

    private boolean isWrong(LatePublisher kind) {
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
        seed(wrong(unit, LatePublisher.PERMITTED));
        server.expect().post().withPath(POLICIES).andReturn(HttpURLConnection.HTTP_CONFLICT, conflict()).times(3);

        assertEquals(Optional.empty(), policies(LatePolicy.RENEW_WAIT).renewed(unit));

        assertFalse(isWrong(LatePublisher.PERMITTED), "the publisher has the rule of an earlier worker");
        assertEquals(right(unit, LatePublisher.PERMITTED).getSpec().getEgress().size(),
                stored(LatePublisher.PERMITTED).getSpec().getEgress().size());
    }

    /** It can go during the push, and then nobody knows whether the work was pushed. */
    @Test
    void aPolicyThatStaysTooLongIsNotUsed() {
        UnitContext unit = unit(StoredUnits.permitted(RUN));
        seedHeldByAPlugin(wrong(unit, LatePublisher.PERMITTED));

        String reason = policies(SHORT).renewed(unit).orElseThrow();

        assertTrue(reason.contains(LatePublisher.PERMITTED.policyName(RUN)), reason);
        assertTrue(reason.contains("finalizer"), reason);
        assertTrue(isWrong(LatePublisher.PERMITTED));
    }

    /** An equal policy that is being deleted goes too, and a publisher that reads the disk needs its way to the forge. */
    @Test
    void aPolicyThatIsBeingDeletedIsNotUsedEvenWhenItIsRightAndTheBuildIsOnItsDisk() {
        UnitContext unit = unit(TestUnits.permitted(RUN));
        seedHeldByAPlugin(right(unit, LatePublisher.PERMITTED));
        client.network().v1().networkPolicies().inNamespace(NAMESPACE).withName(LatePublisher.PERMITTED.policyName(RUN)).delete();

        assertTrue(policies(SHORT).renewed(unit).isPresent());
    }

    @Test
    void anEqualPolicyIsUsedAgain() {
        UnitContext unit = unit(StoredUnits.permitted(RUN));
        String uid = seed(right(unit, LatePublisher.PERMITTED));

        assertEquals(Optional.empty(), policies(SHORT).renewed(unit));

        assertEquals(uid, storedUid(), "a policy that was right was made again");
    }

    @Test
    void aPolicyThatDiffersIsMadeAgainForAPublisherThatReadsTheStore() {
        UnitContext unit = unit(StoredUnits.permitted(RUN));
        String uid = seed(wrong(unit, LatePublisher.PERMITTED));

        assertEquals(Optional.empty(), policies(LatePolicy.RENEW_WAIT).renewed(unit));

        assertNotEquals(uid, storedUid());
        assertFalse(isWrong(LatePublisher.PERMITTED));
    }

    /** Its permit may live for 30 seconds, and the rule of a store is nothing to it. */
    @Test
    void aPublisherThatReadsTheDiskKeepsThePolicyThatIsThere() {
        UnitContext unit = unit(TestUnits.permitted(RUN));
        String uid = seed(wrong(unit, LatePublisher.PERMITTED));

        assertEquals(Optional.empty(), policies(SHORT).renewed(unit));

        assertEquals(uid, storedUid());
    }

    /** The API server fills these two. One that is not stated would make each policy look like a wrong one. */
    @Test
    void thePolicyStatesWhatTheApiServerWouldFill() {
        KubernetesRuntimeConfig config = MockUnits.shortConfig().withStore(StorePeer.block("10.0.0.5/32", 9000));
        NetworkPolicy policy = right(new UnitContext(StoredUnits.permitted(RUN), config, MockUnits.owner(RUN)),
                LatePublisher.PERMITTED);

        assertEquals(List.of("Ingress", "Egress"), policy.getSpec().getPolicyTypes());
        List<NetworkPolicyPort> ports = policy.getSpec().getEgress().stream().map(NetworkPolicyEgressRule::getPorts)
                .flatMap(List::stream).toList();
        assertFalse(ports.isEmpty());
        assertTrue(ports.stream().allMatch(port -> port.getProtocol() != null), ports.toString());
    }

    /** The client alone would wait 10 seconds for one request, and then try it again up to 10 times. */
    @Test
    void anApiServerThatGivesNoAnswerDoesNotMakeTheWaitLonger() throws Exception {
        try (ServerSocket silent = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
             KubernetesClient waiting = new KubernetesClientBuilder().withConfig(new ConfigBuilder()
                     .withMasterUrl("http://127.0.0.1:" + silent.getLocalPort()).withNamespace(NAMESPACE).build()).build()) {
            long began = System.nanoTime();

            String reason = new LatePolicy(waiting, NAMESPACE, SHORT).renewed(unit(StoredUnits.permitted(RUN))).orElseThrow();

            Duration took = Duration.ofNanos(System.nanoTime() - began);
            assertTrue(reason.contains("the API server"), reason);
            assertFalse(reason.contains("finalizer"), reason);
            assertTrue(took.compareTo(SHORT.multipliedBy(2)) < 0, "took " + took);
        }
    }

    @Test
    void aPauseNearTheDeadlineIsShorter() {
        assertEquals(Duration.ofSeconds(1), LatePolicy.pauseWithin(Duration.ofSeconds(20)));
        assertEquals(Duration.ofMillis(300), LatePolicy.pauseWithin(Duration.ofMillis(300)));
    }

    /** A webhook on network policies that is down, for example. No old policy was seen, so none is to blame. */
    @Test
    void aServerThatFailsEachCreateIsNamedAndNoFinalizer() {
        server.expect().post().withPath(POLICIES).andReturn(HttpURLConnection.HTTP_INTERNAL_ERROR, failed()).always();

        String reason = policies(SHORT).renewed(unit(StoredUnits.permitted(RUN))).orElseThrow();

        assertTrue(reason.contains("500"), reason);
        assertFalse(reason.contains("finalizer"), reason);
    }

    /** Both are named: the old policy may be what an operator can remove. */
    @Test
    void aServerThatFailsAfterAnOldPolicyWasSeenNamesBoth() {
        UnitContext unit = unit(StoredUnits.permitted(RUN));
        seedHeldByAPlugin(wrong(unit, LatePublisher.PERMITTED));
        server.expect().post().withPath(POLICIES).andReturn(HttpURLConnection.HTTP_CONFLICT, conflict()).once();
        server.expect().post().withPath(POLICIES).andReturn(HttpURLConnection.HTTP_INTERNAL_ERROR, failed()).always();

        String reason = policies(SHORT).renewed(unit).orElseThrow();

        assertTrue(reason.contains("500"), reason);
        assertTrue(reason.contains("finalizer"), reason);
    }

    private static Object failed() {
        return new StatusBuilder().withCode(HttpURLConnection.HTTP_INTERNAL_ERROR).withReason("InternalError").build();
    }

    /** The second gate follows the first at once, in one worker, so what is there is right. A delete could only lose time. */
    @Test
    void aGateKeepsThePolicyThatIsThere() {
        UnitContext unit = unit(TestUnits.held(RUN));
        seed(wrong(unit, LatePublisher.GATE));
        server.expect().post().withPath(POLICIES).andReturn(HttpURLConnection.HTTP_CONFLICT, conflict()).once();

        policies(SHORT).open(unit, LatePublisher.GATE);

        assertTrue(isWrong(LatePublisher.GATE), "the policy was made again");
    }

    @Test
    void aGateWhosePolicyIsRefusedIsNotMade() {
        server.expect().post().withPath(POLICIES).andReturn(HttpURLConnection.HTTP_FORBIDDEN, forbidden()).once();

        assertThrows(KubernetesClientException.class,
                () -> policies(SHORT).open(unit(TestUnits.held(RUN)), LatePublisher.GATE));
    }

    /** A push is made once: one whose policy is there may have pushed already. */
    @Test
    void aPushWhosePolicyIsThereIsRefusedAndThePolicyStays() {
        UnitContext unit = unit(TestUnits.held(RUN));
        seed(wrong(unit, LatePublisher.PUSH));
        server.expect().post().withPath(POLICIES).andReturn(HttpURLConnection.HTTP_CONFLICT, conflict()).once();

        KubernetesClientException refused = assertThrows(KubernetesClientException.class,
                () -> policies(SHORT).open(unit, LatePublisher.PUSH));

        assertEquals(HttpURLConnection.HTTP_CONFLICT, refused.getCode());
        assertTrue(isWrong(LatePublisher.PUSH));
    }

    private static Object forbidden() {
        return new StatusBuilder().withCode(HttpURLConnection.HTTP_FORBIDDEN).withReason("Forbidden").build();
    }

    /** Another refusal is no policy that is there: waiting would not help, and it must not read as a store without an answer. */
    @Test
    void aRefusedCreateIsNotWaitedFor() {
        server.expect().post().withPath(POLICIES).andReturn(HttpURLConnection.HTTP_FORBIDDEN, forbidden()).once();

        RuntimeCallFailedException refused = assertThrows(RuntimeCallFailedException.class,
                () -> policies(LatePolicy.RENEW_WAIT).renewed(unit(StoredUnits.permitted(RUN))));

        assertTrue(refused.getMessage().contains("403"), refused.getMessage());
    }
}
