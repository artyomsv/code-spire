package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.authorization.v1.SelfSubjectAccessReviewBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyListBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.VersionInfo;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The self-check's server version, permission and default-deny steps against the mock API server. A review's answer
 * cannot be chosen by its body here, so the reviews are answered in the order the check asks them: the chart Role's
 * verbs, then the ones it must not hold.
 */
@EnableKubernetesMockClient
class SelfCheckAccessTest {

    private static final String NAMESPACE = PodFixtures.CONFIG.namespace();

    private static final String REVIEWS = "/apis/authorization.k8s.io/v1/selfsubjectaccessreviews";

    private static final String POLICIES = "/apis/networking.k8s.io/v1/namespaces/" + NAMESPACE + "/networkpolicies";

    KubernetesMockServer server;

    KubernetesClient client;

    /** The mock server answers {@code /version} itself, before any expectation; this sets what it answers. */
    private void serverIs(String minor) {
        server.setVersionInfo(new VersionInfo.Builder().withMajor("1").withMinor(minor).build());
    }

    /** Each review in the check's order, allowed when {@code allowed} says so. */
    private void reviewsAnswer(Predicate<SelfCheckAccess.Permission> allowed) {
        List<SelfCheckAccess.Permission> asked = new ArrayList<>(SelfCheckAccess.REQUIRED);
        asked.addAll(SelfCheckAccess.FORBIDDEN);
        for (SelfCheckAccess.Permission permission : asked) {
            server.expect().post().withPath(REVIEWS).andReturn(201, new SelfSubjectAccessReviewBuilder()
                    .withNewStatus().withAllowed(allowed.test(permission)).endStatus().build()).once();
        }
    }

    private static boolean onlyTheChartRole(SelfCheckAccess.Permission permission) {
        return SelfCheckAccess.REQUIRED.contains(permission);
    }

    private void policiesAre(String... names) {
        NetworkPolicyListBuilder list = new NetworkPolicyListBuilder();
        for (String name : names) {
            list.addToItems(new NetworkPolicyBuilder().withNewMetadata().withName(name).withNamespace(NAMESPACE)
                    .endMetadata().build());
        }
        server.expect().get().withPath(POLICIES).andReturn(200, list.build()).always();
    }

    private ClusterNotFitException refusal() {
        return assertThrows(ClusterNotFitException.class, () -> new SelfCheckAccess(client, NAMESPACE).verify());
    }

    @Test
    void aServerOlderThanOneTwentyNineIsTooOld() {
        serverIs("28+");

        ClusterNotFitException refused = refusal();

        assertEquals(ClusterNotFitException.KUBERNETES_TOO_OLD, refused.reason());
        assertTrue(refused.detail().startsWith("the server is 1.28+"), refused.detail());
    }

    @Test
    void aMissingVerbIsNamed() {
        serverIs("31");
        reviewsAnswer(permission -> onlyTheChartRole(permission)
                && !permission.equals(SelfCheckAccess.Permission.core("delete", "pods")));
        policiesAre(SelfCheckAccess.DEFAULT_DENY);

        ClusterNotFitException refused = refusal();

        assertEquals(ClusterNotFitException.PERMISSION_MISSING, refused.reason());
        assertTrue(refused.detail().startsWith("delete pods in namespace " + NAMESPACE), refused.detail());
    }

    @Test
    void aRoleThatMayReadSecretsIsRefused() {
        serverIs("31");
        reviewsAnswer(permission -> onlyTheChartRole(permission)
                || permission.equals(SelfCheckAccess.Permission.core("get", "secrets")));
        policiesAre(SelfCheckAccess.DEFAULT_DENY);

        ClusterNotFitException refused = refusal();

        assertEquals(ClusterNotFitException.PERMISSION_EXCESS, refused.reason());
        assertTrue(refused.detail().startsWith("get secrets"), refused.detail());
    }

    @Test
    void aRoleThatMayExecIsRefused() {
        serverIs("31");
        reviewsAnswer(permission -> onlyTheChartRole(permission) || permission.subresource().equals("exec"));
        policiesAre(SelfCheckAccess.DEFAULT_DENY);

        ClusterNotFitException refused = refusal();

        assertEquals(ClusterNotFitException.PERMISSION_EXCESS, refused.reason());
        assertTrue(refused.detail().startsWith("create pods/exec"), refused.detail());
    }

    /**
     * Each other verb the Role must never hold, named here rather than read from {@link SelfCheckAccess#FORBIDDEN}:
     * a verb dropped from that list must fail its own case.
     */
    @ParameterizedTest(name = "{4}")
    @CsvSource({
            "list,   '',                secrets,         '',                  list secrets",
            "watch,  '',                secrets,         '',                  watch secrets",
            "create, '',                pods,            attach,              create pods/attach",
            "create, '',                pods,            portforward,         create pods/portforward",
            "patch,  '',                pods,            ephemeralcontainers, patch pods/ephemeralcontainers",
            "patch,  networking.k8s.io, networkpolicies, '',                  patch networkpolicies"})
    void aRoleThatHoldsAnotherForbiddenVerbIsRefused(String verb, String group, String resource, String subresource,
            String named) {
        SelfCheckAccess.Permission excess = new SelfCheckAccess.Permission(verb, group, resource, subresource);
        serverIs("31");
        reviewsAnswer(permission -> onlyTheChartRole(permission) || permission.equals(excess));
        policiesAre(SelfCheckAccess.DEFAULT_DENY);

        ClusterNotFitException refused = refusal();

        assertEquals(ClusterNotFitException.PERMISSION_EXCESS, refused.reason());
        assertTrue(refused.detail().startsWith(named + " in namespace"), refused.detail());
    }

    @Test
    void aNamespaceWithoutDefaultDenyIsRefused() {
        serverIs("31");
        reviewsAnswer(SelfCheckAccessTest::onlyTheChartRole);
        policiesAre("test-other-policy");

        ClusterNotFitException refused = refusal();

        assertEquals(ClusterNotFitException.DEFAULT_DENY_MISSING, refused.reason());
    }

    /** A worker bound to a namespaced Role may make every request here; a cluster-scoped read would be refused. */
    @Test
    void itAsksForNoClusterScopedRead() throws InterruptedException {
        serverIs("31");
        reviewsAnswer(SelfCheckAccessTest::onlyTheChartRole);
        policiesAre(SelfCheckAccess.DEFAULT_DENY);

        assertDoesNotThrow(() -> new SelfCheckAccess(client, NAMESPACE).verify());

        int requests = server.getRequestCount();
        assertTrue(requests >= SelfCheckAccess.REQUIRED.size() + SelfCheckAccess.FORBIDDEN.size() + 1,
                "every review and the policy list reached the server: " + requests);
        for (int index = 0; index < requests; index++) {
            // Already received, so none of these waits.
            String path = server.takeRequest(1, TimeUnit.SECONDS).getPath();
            assertTrue(path.equals("/version") || path.equals(REVIEWS)
                    || path.startsWith("/api/v1/namespaces/" + NAMESPACE + "/")
                    || path.startsWith(POLICIES), path);
        }
    }
}
