package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.ConfigMapBuilder;
import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.api.model.ObjectMeta;
import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.api.model.PersistentVolumeClaimBuilder;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The self-check's removals on the mock API server (CRUD mode). No kubelet runs there, so a probe pod never starts and
 * the check fails on its own deadline: the short config gives it three seconds. The mock server stamps every object's
 * creation time itself, so an old check is one created in an earlier second, seen through a clock ten minutes later.
 */
@EnableKubernetesMockClient(crud = true)
class SelfCheckCleanupTest {

    private static final String NAMESPACE = MockUnits.NAMESPACE;

    KubernetesMockServer server;

    KubernetesClient client;

    private ClusterSelfCheck check() {
        return new ClusterSelfCheck(client, MockUnits.shortConfig(), Clock.systemUTC());
    }

    private static ObjectMeta meta(String name, Map<String, String> labels) {
        return new ObjectMetaBuilder().withName(name).withNamespace(NAMESPACE).withLabels(labels).build();
    }

    /** A pod, a policy, an anchor and a storage claim of one check; returns the creation times the server stamped. */
    private List<Instant> seedCheck(String id) {
        Map<String, String> labels = SelfCheckManifests.labels(id);
        List<HasMetadata> created = List.of(
                client.configMaps().inNamespace(NAMESPACE).resource(new ConfigMapBuilder()
                        .withMetadata(meta(SelfCheckManifests.anchorName(id), labels)).build()).create(),
                client.pods().inNamespace(NAMESPACE).resource(new PodBuilder()
                        .withMetadata(meta(SelfCheckManifests.podName(id, "peer"), labels)).build()).create(),
                client.network().v1().networkPolicies().inNamespace(NAMESPACE).resource(new NetworkPolicyBuilder()
                        .withMetadata(meta(SelfCheckManifests.podName(id, "peer"), labels)).build()).create(),
                client.persistentVolumeClaims().inNamespace(NAMESPACE).resource(new PersistentVolumeClaimBuilder()
                        .withMetadata(meta(SelfCheckStorage.claimName(id), labels)).build()).create());
        return created.stream().map(object -> Instant.parse(object.getMetadata().getCreationTimestamp())).toList();
    }

    /** Waits until the wall clock is in a later second than {@code instant}, the precision of a creation time. */
    private static void waitPast(Instant instant) throws InterruptedException {
        while (!Instant.now().truncatedTo(ChronoUnit.SECONDS).isAfter(instant)) {
            Thread.sleep(100);
        }
    }

    /** The names of every object of the namespace that carries the self-check's role. */
    private List<String> selfCheckObjects() {
        Map<String, String> role = Map.of(UnitNames.ROLE_LABEL, SelfCheckManifests.ROLE);
        List<HasMetadata> objects = new ArrayList<>();
        objects.addAll(client.pods().inNamespace(NAMESPACE).withLabels(role).list().getItems());
        objects.addAll(client.network().v1().networkPolicies().inNamespace(NAMESPACE).withLabels(role).list()
                .getItems());
        objects.addAll(client.configMaps().inNamespace(NAMESPACE).withLabels(role).list().getItems());
        objects.addAll(client.persistentVolumeClaims().inNamespace(NAMESPACE).withLabels(role).list().getItems());
        return objects.stream().map(object -> object.getKind() + "/" + object.getMetadata().getName()).sorted()
                .toList();
    }

    @Test
    void leftoversOlderThanTenMinutesAreRemovedAndYoungerOnesAreKept() throws InterruptedException {
        String unitAnchor = UnitNames.anchor("TEST-run-not-a-check");
        client.configMaps().inNamespace(NAMESPACE).resource(new ConfigMapBuilder()
                .withMetadata(meta(unitAnchor, UnitNames.labels("TEST-run-not-a-check", "anchor"))).build())
                .create();
        Instant lastOld = Collections.max(seedCheck("0000aaaa"));
        waitPast(lastOld);
        Instant firstYoung = Collections.min(seedCheck("0000bbbb"));
        Clock tenMinutesLater = Clock.fixed(firstYoung.plus(ClusterSelfCheck.leftoverAge(MockUnits.shortConfig())),
                ZoneOffset.UTC);

        new ClusterSelfCheck(client, MockUnits.shortConfig(), tenMinutesLater).removeLeftovers();

        String young = SelfCheckManifests.anchorName("0000bbbb");
        assertEquals(List.of("ConfigMap/" + young, "NetworkPolicy/" + young + "-peer",
                "PersistentVolumeClaim/" + young + "-storage", "Pod/" + young + "-peer"), selfCheckObjects());
        assertEquals(unitAnchor, client.configMaps().inNamespace(NAMESPACE).withName(unitAnchor).get()
                .getMetadata().getName(), "a unit's anchor is never a self-check leftover");
    }

    /** The fixtures' timeouts: a 60 s start timeout and a 60 s seal deadline bound a check at two minutes. */
    @Test
    void shortTimeoutsKeepTheTenMinuteFloor() {
        assertEquals(Duration.ofMinutes(10), ClusterSelfCheck.leftoverAge(PodFixtures.CONFIG));
    }

    /** The chart's 300 s start timeout and 60 s seal deadline: twice 360 s plus 60 s is 13 minutes, over the floor. */
    @Test
    void longTimeoutsDeriveTheAgeFromTheCheckBound() {
        KubernetesRuntimeConfig base = PodFixtures.CONFIG;
        KubernetesRuntimeConfig slow = new KubernetesRuntimeConfig(base.namespace(), base.publisherImage(),
                base.egressImage(), base.sealCanaries(), base.apiCanary(), base.dnsAddress(), base.dnsNamespace(),
                base.dnsLabels(), base.extraAllowedCidrs(), base.extraDeniedCidrs(), base.sealRounds(),
                base.sealTimeout(), Duration.ofSeconds(60), Duration.ofSeconds(300), base.initTimeout(),
                base.agentRequestCpu(), base.agentRequestMemory(), base.nodeCanary());

        assertEquals(Duration.ofSeconds(780), ClusterSelfCheck.leftoverAge(slow));
    }

    @Test
    void theChecksOwnObjectsAreRemovedWhenAProbeFails() {
        seedCheck("0000bbbb");

        ClusterNotFitException failed = assertThrows(ClusterNotFitException.class,
                () -> check().probeOnce(SelfCheckManifestsTest.WORKER));

        assertEquals(ClusterNotFitException.SELF_CHECK_UNFINISHED, failed.reason());
        String young = SelfCheckManifests.anchorName("0000bbbb");
        assertEquals(List.of("ConfigMap/" + young, "NetworkPolicy/" + young + "-peer",
                "PersistentVolumeClaim/" + young + "-storage", "Pod/" + young + "-peer"),
                selfCheckObjects(), "only this check's objects are removed; another worker's check is kept");
    }

    @Test
    void aMissingNamespaceIsNamed() {
        server.expect().post().withPath("/api/v1/namespaces/" + NAMESPACE + "/pods").andReturn(404,
                new StatusBuilder().withCode(404).withReason("NotFound").withMessage("TEST not found").build())
                .always();

        ClusterNotFitException failed = assertThrows(ClusterNotFitException.class,
                () -> check().probeOnce(SelfCheckManifestsTest.WORKER));

        assertEquals(ClusterNotFitException.RUN_NAMESPACE_MISSING, failed.reason());
        assertEquals(List.of(), selfCheckObjects(), "the anchor and the policies made before the refusal are removed");
    }
}
