package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.RunUnitSpec;
import io.fabric8.kubernetes.api.model.DeleteOptions;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyBuilder;
import io.fabric8.kubernetes.client.ConfigBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientBuilder;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import io.fabric8.mockwebserver.http.RecordedRequest;
import java.net.HttpURLConnection;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** What {@link LatePolicy} asks the API server for a permitted publication, how often, and for how long. */
@EnableKubernetesMockClient(crud = true)
class LatePolicyRequestsTest {
    private static final String RUN = "TEST-run-late-policy-requests";
    private static final String NAMESPACE = HeldMocks.NAMESPACE;
    private static final String POLICIES = "/apis/networking.k8s.io/v1/namespaces/" + NAMESPACE + "/networkpolicies";
    private static final String POLICY = POLICIES + "/" + LatePublisher.PERMITTED.policyName(RUN);

    KubernetesClient client;
    KubernetesMockServer server;

    private static UnitContext unit(RunUnitSpec spec) {
        return new UnitContext(spec, MockUnits.shortConfig(), MockUnits.owner(RUN));
    }

    private static Optional<String> renewed(KubernetesClient client, UnitContext unit) {
        return new LatePolicy(client, NAMESPACE, LatePolicy.RENEW_WAIT).renewed(unit);
    }

    /** A policy of an earlier worker, which opens nothing. */
    private NetworkPolicyBuilder wrong(UnitContext unit) {
        return new NetworkPolicyBuilder(UnitPolicies.late(unit, RUN, LatePublisher.PERMITTED))
                .editSpec().withEgress(List.of()).endSpec();
    }

    private NetworkPolicy seed(NetworkPolicy policy) {
        return client.network().v1().networkPolicies().inNamespace(NAMESPACE).resource(policy).create();
    }

    private static Object status(int code) {
        return new StatusBuilder().withCode(code).withReason("TEST").build();
    }

    private List<DeleteOptions> deletes() throws InterruptedException {
        List<DeleteOptions> deletes = new ArrayList<>();
        int received = server.getRequestCount();
        for (int index = 0; index < received; index++) {
            RecordedRequest request = server.takeRequest(1, TimeUnit.SECONDS);
            if ("DELETE".equals(request.getMethod()) && POLICY.equals(request.getPath())) {
                deletes.add(client.getKubernetesSerialization().unmarshal(request.getUtf8Body(), DeleteOptions.class));
            }
        }
        return deletes;
    }

    /** By its name alone, a repeated delete could take away the right policy that an operator made meanwhile. */
    @Test
    void onlyThePolicyThatWasComparedIsDeleted() throws Exception {
        UnitContext unit = unit(StoredUnits.permitted(RUN));
        NetworkPolicy old = seed(wrong(unit).build());

        assertEquals(Optional.empty(), renewed(client, unit));

        List<DeleteOptions> deletes = deletes();
        assertEquals(1, deletes.size());
        assertNotNull(old.getMetadata().getResourceVersion());
        assertEquals(old.getMetadata().getResourceVersion(), deletes.getFirst().getPreconditions().getResourceVersion());
    }

    /** The policy is another one now. That is no refusal: it is looked at, and here it is wrong too. */
    @Test
    void aPolicyThatChangedBeforeItsDeleteIsLookedAtAgain() throws Exception {
        UnitContext unit = unit(StoredUnits.permitted(RUN));
        seed(wrong(unit).build());
        server.expect().delete().withPath(POLICY)
                .andReturn(HttpURLConnection.HTTP_CONFLICT, status(HttpURLConnection.HTTP_CONFLICT)).once();

        assertEquals(Optional.empty(), renewed(client, unit));

        assertEquals(2, deletes().size());
    }

    /** Its permit may live for 30 seconds, and a publisher that starts after most of them cannot push any more. */
    @Test
    void aPublisherThatReadsTheDiskWaitsForAShortTimeOnly() {
        UnitContext unit = unit(TestUnits.permitted(RUN));
        seed(wrong(unit).editMetadata().addToFinalizers("test.example/held").endMetadata().build());
        client.network().v1().networkPolicies().inNamespace(NAMESPACE).withName(LatePublisher.PERMITTED.policyName(RUN)).delete();

        String reason = renewed(client, unit).orElseThrow();

        assertTrue(reason.contains("within 5 s"), reason);
    }

    /**
     * The client's own retries would come every 10 ms here, each with the whole time limit. Without them the three failures
     * cost three pauses of {@link TransientReads}.
     */
    @Test
    void theClientDoesNotTryAgainByItself() {
        server.expect().post().withPath(POLICIES)
                .andReturn(HttpURLConnection.HTTP_INTERNAL_ERROR, status(HttpURLConnection.HTTP_INTERNAL_ERROR)).times(3);
        try (KubernetesClient eager = new KubernetesClientBuilder().withConfig(new ConfigBuilder(client.getConfiguration())
                .withRequestRetryBackoffLimit(10).withRequestRetryBackoffInterval(10).build()).build()) {
            long began = System.nanoTime();

            assertEquals(Optional.empty(), renewed(eager, unit(StoredUnits.permitted(RUN))));

            Duration took = Duration.ofNanos(System.nanoTime() - began);
            assertTrue(took.compareTo(TransientReads.PAUSE.multipliedBy(3)) >= 0, "took " + took);
        }
    }
}
