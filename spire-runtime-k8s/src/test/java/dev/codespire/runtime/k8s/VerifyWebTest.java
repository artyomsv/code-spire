package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.CheckInternet;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.EnterpriseEnvironment;
import dev.codespire.runtime.UnitRefusedException;
import dev.codespire.runtime.VerifyRun;
import dev.codespire.runtime.VerifyUnitSpec;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A verify whose checks may open hosts, on the mock API server: the attempt's web proxy pod comes after the prepare
 * credential is gone and before the checks pod, and it leaves with the attempt.
 */
@EnableKubernetesMockClient(crud = true)
class VerifyWebTest {

    private static final CheckInternet LISTED = CheckInternet.through(
            new EgressPolicy(EgressPolicy.Mode.ENFORCE, Set.of("registry.example.test")));

    KubernetesClient client;
    KubernetesMockServer server;

    private VerifyMocks verify;

    @BeforeEach
    void aParkedBuild() {
        new HeldMocks(client).seedParked(VerifyMocks.RUN);
        verify = new VerifyMocks(client, server);
    }

    private static VerifyUnitSpec listed(String... commands) {
        return VerifyMocks.spec(commands).withInternet(LISTED);
    }

    /** A checks pod that was made and stopped is gone by now; its policy is not, so the policy tells. */
    private void assertNoChecksPodWasMade() {
        assertNull(verify.pod(VerifyMocks.checksPod()));
        assertFalse(verify.left().contains("NetworkPolicy/" + VerifyNames.policyOf(VerifyMocks.checksPod())),
                "a checks pod was made with no way out: " + verify.left());
    }

    private static List<Integer> exits(VerifyRun run) {
        return run.checks().stream().map(VerifyRun.Check::exitCode).toList();
    }

    /** The order that keeps the forge credential away from everything that serves the agent's code. */
    @Test
    void theWebProxyComesAfterThePrepareCredentialAndBeforeTheChecks() {
        CompletableFuture<VerifyRun> verifying = verify.verifying(listed("TEST-one"), () -> true);
        verify.units.awaitPod(VerifyMocks.preparePod());
        assertNull(verify.pod(VerifyMocks.webPod()), "a web proxy beside the prepare credential");
        assertNull(verify.webSecret());
        verify.prepares(VerifyMocks.HEAD);

        verify.units.awaitPod(VerifyMocks.webPod());

        assertNull(verify.secret(), "the credential that can push outlived the prepare pod");
        assertNotNull(verify.webSecret(), "the web proxy has no configuration");
        assertNull(verify.pod(VerifyMocks.checksPod()), "a check started before its way out listened");
        verify.webListens();
        verify.units.awaitPod(VerifyMocks.checksPod());
        verify.checksAre(VerifyMocks.Phase.SUCCEEDED, VerifyMocks.exited(0, 0));

        assertEquals(List.of(0), exits(VerifyMocks.resultOf(verifying)));
    }

    @Test
    void theChecksFindTheWebProxyByNameAtItsAddress() {
        CompletableFuture<VerifyRun> verifying = verify.verifying(listed("TEST-one"), () -> true);
        verify.prepares(VerifyMocks.HEAD);
        verify.units.awaitPod(VerifyMocks.webPod());
        verify.webListens();
        verify.units.awaitPod(VerifyMocks.checksPod());

        Pod checks = verify.pod(VerifyMocks.checksPod());

        assertEquals(1, checks.getSpec().getHostAliases().size());
        assertEquals(PodFixtures.PROXY_IP, checks.getSpec().getHostAliases().getFirst().getIp());
        assertEquals(List.of("spire-web"), checks.getSpec().getHostAliases().getFirst().getHostnames());
        verify.checksAre(VerifyMocks.Phase.SUCCEEDED, VerifyMocks.exited(0, 0));
        VerifyMocks.resultOf(verifying);
    }

    @Test
    void removingTheAttemptTakesItsWebProxyItsPolicyAndItsConfiguration() {
        CompletableFuture<VerifyRun> verifying = verify.verifying(listed("TEST-one"), () -> true);
        verify.prepares(VerifyMocks.HEAD);
        verify.units.awaitPod(VerifyMocks.webPod());
        verify.webListens();
        verify.units.awaitPod(VerifyMocks.checksPod());
        verify.checksAre(VerifyMocks.Phase.SUCCEEDED, VerifyMocks.exited(0, 0));
        VerifyMocks.resultOf(verifying);
        assertTrue(verify.left().contains("Pod/" + VerifyMocks.webPod()), verify.left().toString());
        assertTrue(verify.left().contains("Secret/" + VerifyNames.webSecret(VerifyMocks.RUN, VerifyMocks.ATTEMPT)),
                verify.left().toString());

        verify.units.runtime().removeVerify(MockUnits.handle(VerifyMocks.RUN), VerifyMocks.ATTEMPT);

        assertEquals(List.of(), verify.left());
    }

    /** With no setting, and with the setting off, a check reaches DNS and nothing else: no pod is made for it. */
    @Test
    void closedChecksHaveNoWebProxy() {
        VerifyUnitSpec closed = VerifyMocks.spec("TEST-one").withInternet(CheckInternet.CLOSED);
        CompletableFuture<VerifyRun> verifying = verify.verifying(closed, () -> true);
        verify.prepares(VerifyMocks.HEAD);
        verify.units.awaitPod(VerifyMocks.checksPod());

        assertNull(verify.pod(VerifyMocks.webPod()));
        assertNull(verify.webSecret());
        assertTrue(verify.pod(VerifyMocks.checksPod()).getSpec().getHostAliases().isEmpty());
        verify.checksAre(VerifyMocks.Phase.SUCCEEDED, VerifyMocks.exited(0, 0));
        VerifyMocks.resultOf(verifying);
    }

    /** A proxy whose seal failed is no way out, and a check behind it would fail for no reason of its own. */
    @Test
    void aWebProxyThatEndsBeforeItListensRunsNoCheck() {
        CompletableFuture<VerifyRun> verifying = verify.verifying(listed("TEST-one"), () -> true);
        verify.prepares(VerifyMocks.HEAD);
        verify.units.awaitPod(VerifyMocks.webPod());
        verify.units.setStatus(VerifyMocks.webPod(), new MockUnits.Status("Failed", null,
                List.of(MockUnits.ended(PodSupport.SEAL, 1)), List.of()));

        VerifyRun run = VerifyMocks.resultOf(verifying);

        assertEquals(Collections.singletonList(null), exits(run));
        assertFalse(run.timedOut());
        assertNoChecksPodWasMade();
    }

    @Test
    void theTimeLimitWhileTheWebProxyStartsIsATimeoutWithNoCheck() {
        VerifyUnitSpec brief = VerifyMocks.spec(VerifyMocks.ATTEMPT, Duration.ofSeconds(6), "TEST-one").withInternet(LISTED);
        CompletableFuture<VerifyRun> verifying = verify.verifying(brief, () -> true);
        verify.prepares(VerifyMocks.HEAD);
        verify.units.awaitPod(VerifyMocks.webPod());
        verify.webRunsAndDoesNotListen();

        VerifyRun run = VerifyMocks.resultOf(verifying);

        assertTrue(run.timedOut());
        assertEquals(Collections.singletonList(null), exits(run));
        assertNoChecksPodWasMade();
    }

    @Test
    void aStopWhileTheWebProxyStartsRunsNoCheck() {
        AtomicBoolean mayContinue = new AtomicBoolean(true);
        CompletableFuture<VerifyRun> verifying = verify.verifying(listed("TEST-one"), mayContinue::get);
        verify.prepares(VerifyMocks.HEAD);
        verify.units.awaitPod(VerifyMocks.webPod());
        verify.webRunsAndDoesNotListen();
        mayContinue.set(false);

        VerifyRun run = VerifyMocks.resultOf(verifying);

        assertEquals(List.of(), run.checks());
        assertFalse(run.timedOut());
        assertNoChecksPodWasMade();
    }

    /** The web proxy would have to chain to the corporate proxy, which this arm's units do not do either. */
    @Test
    void checksThatOpenHostsAreRefusedBehindACorporateProxyBeforeAnyObject() {
        VerifyUnitSpec plain = listed("TEST-one");
        VerifyUnitSpec corporate = new VerifyUnitSpec(plain.runId(), plain.attemptId(), plain.prepare(), plain.checks(),
                new EnterpriseEnvironment(List.of(), Map.of("HTTPS_PROXY", "http://proxy.corp.example.test:3128")),
                plain.memoryBytes(), plain.nanoCpus(), plain.diskBytes(), plain.timeout()).withInternet(LISTED);

        UnitRefusedException refused = assertThrows(UnitRefusedException.class, () -> verify.units.runtime()
                .verifyHeld(MockUnits.handle(VerifyMocks.RUN), HeldMocks.BINDING, corporate, () -> true));

        assertEquals(UnitRefusals.BEHIND_CORPORATE_PROXY, refused.detail());
        assertEquals(List.of(), verify.left());
    }

    /** A worker that died mid-verify left its web proxy; whoever takes the check over removes it by the attempt alone. */
    @Test
    void theRemovalOfAnAttemptTakesItsWebProxy() {
        VerifyUnit dead = VerifyMocks.unit(
                VerifyMocks.spec(VerifyMocks.OTHER_ATTEMPT, Duration.ofSeconds(60), "TEST-one").withInternet(LISTED));
        client.secrets().inNamespace(VerifyMocks.NAMESPACE).resource(VerifyPods.webSecret(dead)).create();
        client.network().v1().networkPolicies().inNamespace(VerifyMocks.NAMESPACE).resource(VerifyPolicies.web(dead)).create();
        client.pods().inNamespace(VerifyMocks.NAMESPACE).resource(VerifyPods.web(dead, 60)).create();
        assertNotNull(verify.pod(dead.webPod()), "the case this test is for");

        verify.units.runtime().removeVerify(MockUnits.handle(VerifyMocks.RUN), VerifyMocks.OTHER_ATTEMPT);

        assertNull(verify.pod(dead.webPod()), "left() reads the same list as the removal, so it cannot see a pod that both miss");
        assertEquals(List.of(), verify.left());
        assertNull(client.secrets().inNamespace(VerifyMocks.NAMESPACE)
                .withName(VerifyPods.webSecret(dead).getMetadata().getName()).get());
    }
}
