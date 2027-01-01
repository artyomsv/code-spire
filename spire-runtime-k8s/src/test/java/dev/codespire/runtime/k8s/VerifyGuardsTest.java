package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.CheckInternet;
import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.EnterpriseEnvironment;
import dev.codespire.runtime.HostMount;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RuntimeCallFailedException;
import dev.codespire.runtime.UnitRefusedException;
import dev.codespire.runtime.VerifyRun;
import dev.codespire.runtime.VerifyUnitSpec;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.Status;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import java.net.HttpURLConnection;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * What a verify refuses before it makes anything, and what stops it between its two pods. A refusal that came later
 * would leave a claim, or the forge credential, in the namespace.
 */
@EnableKubernetesMockClient(crud = true)
class VerifyGuardsTest {
    private static final String RUN = VerifyMocks.RUN;
    private static final String NAMESPACE = VerifyMocks.NAMESPACE;
    private static final CheckInternet LISTED = CheckInternet.through(
            new EgressPolicy(EgressPolicy.Mode.ENFORCE, Set.of("registry.example.test")));
    private static final RunHandle HANDLE = MockUnits.handle(RUN);
    private static final String VOLUME = VerifyUnitSpec.VOLUME_PREFIX + VerifyMocks.ATTEMPT;

    KubernetesClient client;
    KubernetesMockServer server;

    private HeldMocks held;
    private VerifyMocks verify;

    @BeforeEach
    void arm() {
        held = new HeldMocks(client);
        verify = new VerifyMocks(client, server);
    }

    private VerifyRun verifyNow(RunHandle handle, PublicationKey binding, VerifyUnitSpec spec) {
        return verify.units.runtime().verifyHeld(handle, binding, spec, () -> true);
    }

    private static VerifyUnitSpec with(ContainerSpec check, EnterpriseEnvironment enterprise) {
        return new VerifyUnitSpec(RUN, VerifyMocks.ATTEMPT, VerifyMocks.prepare(VerifyMocks.PUBLISHER_IMAGE, VOLUME),
                List.of(check), enterprise, 4L << 30, 2_000_000_000L, 2L << 30, Duration.ofSeconds(60));
    }

    /** The quota plugin's answer: a Forbidden whose message, which is never carried, names the quota. */
    private static Status forbidden() {
        return new StatusBuilder().withCode(403).withReason("Forbidden")
                .withMessage("TEST exceeded quota: TEST-quota").build();
    }

    /** Any other Forbidden: a right the arm has not. */
    private static Status notAllowed() {
        return new StatusBuilder().withCode(HttpURLConnection.HTTP_FORBIDDEN).withReason("Forbidden")
                .withMessage("TEST not allowed").build();
    }

    private void refuseTheDeleteOf(String path) {
        server.expect().delete().withPath(path).andReturn(403, forbidden()).always();
    }

    private void refuseEveryNew(String path) {
        refuseEveryNew(path, forbidden());
    }

    private void refuseEveryNew(String path, Status refusal) {
        server.expect().post().withPath(path).andReturn(HttpURLConnection.HTTP_FORBIDDEN, refusal).always();
    }

    /** The flow itself, to ask it for the step after a prepare that took until the build was revoked or the time was up. */
    private VerifyUnits flow() {
        return new VerifyUnits(client, MockUnits.shortConfig(), new VerifyPods(held.disk()));
    }

    @Test
    void noChecksPodIsMadeForABuildThatWasRevokedWhileItsCheckpointWasPrepared() {
        held.seedParked(RUN);
        VerifyWait.Bounds revoked =
                new VerifyWait.Bounds(System.nanoTime() + Duration.ofMinutes(1).toNanos(), () -> false);

        VerifyRun run = flow().check(VerifyMocks.unit(VerifyMocks.spec("TEST-one")), new VerifyUnits.Prepared(VerifyMocks.HEAD, VerifyMocks.PULL), revoked);

        assertEquals(List.of(), run.checks());
        assertFalse(run.timedOut());
        assertEquals(List.of(), verify.left(), "the agent's code got a pod after its build was revoked");
    }

    @Test
    void noChecksPodIsMadeWhenTheTimeLimitPassedWhileTheCheckpointWasPrepared() {
        held.seedParked(RUN);
        VerifyWait.Bounds over = new VerifyWait.Bounds(System.nanoTime() - 1, () -> true);

        VerifyRun run = flow().check(VerifyMocks.unit(VerifyMocks.spec("TEST-one")), new VerifyUnits.Prepared(VerifyMocks.HEAD, VerifyMocks.PULL), over);

        assertTrue(run.timedOut());
        assertEquals(Collections.singletonList(null), run.checks().stream().map(VerifyRun.Check::exitCode).toList());
        assertEquals(List.of(), verify.left(), "a check started after the time limit");
    }

    @Test
    void aVerifyNamesTheRunItChecks() {
        held.seedParked(RUN);

        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> verifyNow(MockUnits.handle("TEST-another-run"), HeldMocks.BINDING, VerifyMocks.spec("TEST-one")));

        assertEquals(VerifyUnits.WRONG_RUN, refused.getMessage());
        assertEquals(List.of(), verify.left());
    }

    @Test
    void aUnitThatIsNotHeldOrIsHeldForAnotherBindingIsNotChecked() {
        verify.units.seedAnchor(RUN);
        assertThrows(IllegalStateException.class, () -> verifyNow(HANDLE, HeldMocks.BINDING, VerifyMocks.spec("TEST-one")));
        client.configMaps().inNamespace(NAMESPACE).withName(UnitNames.anchor(RUN)).delete();
        held.seedParked(RUN);

        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> verifyNow(HANDLE, new PublicationKey("d".repeat(64)), VerifyMocks.spec("TEST-one")));

        assertEquals(HeldUnits.NOT_THIS_BINDING, refused.getMessage());
        assertEquals(List.of(), verify.left());
    }

    /** A pod of the build that still runs could go on writing to the claim that the prepare pod reads. */
    @Test
    void aBuildWhoseAgentPodOrGatePodHasNotEndedIsNotChecked() {
        held.seedParked(RUN);
        UnitContext unit = held.unit(RUN);
        for (Pod stillThere : List.of(UnitPod.of(unit, PodFixtures.PROXY_IP, held.disk()),
                PublisherPod.of(unit, held.disk(), LatePublisher.GATE))) {
            String name = stillThere.getMetadata().getName();
            client.pods().inNamespace(NAMESPACE).resource(stillThere).create();

            IllegalStateException refused = assertThrows(IllegalStateException.class,
                    () -> verifyNow(HANDLE, HeldMocks.BINDING, VerifyMocks.spec("TEST-one")), name);

            assertEquals(HeldPublication.BUILD_NOT_ENDED, refused.getMessage(), name);
            assertEquals(List.of(), verify.left(), name);
            client.pods().inNamespace(NAMESPACE).withName(name).delete();
        }
    }

    @Test
    void anImageThatIsNotPinnedIsRefusedBeforeAnyObject() {
        held.seedParked(RUN);
        VerifyUnitSpec unpinned = with(VerifyMocks.check("TEST-agent:latest", VOLUME, "TEST-one"),
                EnterpriseEnvironment.NONE);

        UnitRefusedException refused = assertThrows(UnitRefusedException.class,
                () -> verifyNow(HANDLE, HeldMocks.BINDING, unpinned));

        assertEquals(UnitRefusals.IMAGE_NOT_PINNED, refused.detail());
        assertEquals(List.of(), verify.left());
    }

    @Test
    void aHostMountIsRefusedBeforeAnyObject() {
        held.seedParked(RUN);
        VerifyUnitSpec mounted = with(VerifyMocks.check(VerifyMocks.AGENT_IMAGE, VOLUME, "TEST-one"),
                new EnterpriseEnvironment(List.of(new HostMount("/etc/TEST-ca.pem", "/etc/ssl/TEST-ca.pem")), Map.of()));

        UnitRefusedException refused = assertThrows(UnitRefusedException.class,
                () -> verifyNow(HANDLE, HeldMocks.BINDING, mounted));

        assertEquals(UnitRefusals.NO_HOST_MOUNTS, refused.detail());
        assertEquals(List.of(), verify.left());
    }

    /** The write token must not be in the namespace beside the agent's code. */
    @Test
    void noCheckRunsWhenThePrepareCredentialCannotBeDeleted() {
        held.seedParked(RUN);
        CompletableFuture<VerifyRun> verifying = verify.verifying(VerifyMocks.spec("TEST-one"), () -> true);
        verify.units.awaitPod(VerifyMocks.preparePod());
        refuseTheDeleteOf("/api/v1/namespaces/" + NAMESPACE + "/secrets/" + VerifyNames.secret(RUN, VerifyMocks.ATTEMPT));
        verify.prepares(VerifyMocks.HEAD);

        RuntimeException failed = VerifyMocks.failureOf(verifying);

        assertTrue(failed instanceof RuntimeCallFailedException, failed.toString());
        assertTrue(failed.getMessage().contains("could not delete the prepare credential"), failed.getMessage());
        assertNull(verify.pod(VerifyMocks.checksPod()), "a check ran beside a credential that can push");
    }

    /** A full namespace: the verify could not run, and the answer names the quota. */
    @Test
    void aRefusedClaimIsNamedAndLeavesNothing() {
        held.seedParked(RUN);
        refuseEveryNew("/api/v1/namespaces/" + NAMESPACE + "/persistentvolumeclaims");

        RuntimeCallFailedException failed = assertThrows(RuntimeCallFailedException.class,
                () -> verifyNow(HANDLE, HeldMocks.BINDING, VerifyMocks.spec("TEST-one")));

        assertTrue(failed.getMessage().contains("quota_exceeded"), failed.getMessage());
        assertTrue(failed.isQuotaFull(), "the gate must be able to tell the operator what to do");
        assertFalse(failed.getMessage().contains("TEST-quota"), "the raw status message reached the failure");
        assertEquals(List.of(), verify.left());
    }

    /** The checks pod asks for more than the prepare pod gave back: the quota can be full only now. */
    @Test
    void aCheckPodTheQuotaRefusesKeepsThePreparedHead() {
        held.seedParked(RUN);
        CompletableFuture<VerifyRun> verifying = verify.verifying(VerifyMocks.spec("TEST-one"), () -> true);
        verify.units.awaitPod(VerifyMocks.preparePod());
        refuseEveryNew("/api/v1/namespaces/" + NAMESPACE + "/pods");
        verify.prepares(VerifyMocks.HEAD);

        assertEquals(new VerifyRun(VerifyMocks.HEAD, VerifyRun.Prepare.NO_ROOM, List.of(), false),
                VerifyMocks.resultOf(verifying));
    }

    /** A web proxy the API server refuses for another reason: no check ran, and the head is still told. */
    @Test
    void aWebProxyThatCannotBeCreatedKeepsThePreparedHead() {
        held.seedParked(RUN);
        VerifyUnitSpec opensAHost = VerifyMocks.spec("TEST-one").withInternet(LISTED);
        CompletableFuture<VerifyRun> verifying = verify.verifying(opensAHost, () -> true);
        verify.units.awaitPod(VerifyMocks.preparePod());
        refuseEveryNew("/api/v1/namespaces/" + NAMESPACE + "/pods", notAllowed());
        verify.prepares(VerifyMocks.HEAD);

        assertEquals(new VerifyRun(VerifyMocks.HEAD, VerifyRun.Prepare.PREPARED, List.of(), false),
                VerifyMocks.resultOf(verifying));
    }

    /** As on the Docker arm: a check that could not be created ran nothing, and that is never a pass. */
    @Test
    void aCheckPodThatCannotBeCreatedRanNothing() {
        held.seedParked(RUN);
        CompletableFuture<VerifyRun> verifying = verify.verifying(VerifyMocks.spec("TEST-one"), () -> true);
        verify.units.awaitPod(VerifyMocks.preparePod());
        refuseEveryNew("/api/v1/namespaces/" + NAMESPACE + "/pods", notAllowed());
        verify.prepares(VerifyMocks.HEAD);

        VerifyRun run = VerifyMocks.resultOf(verifying);

        assertEquals(VerifyRun.Prepare.PREPARED, run.prepare());
        assertEquals(Collections.singletonList(null), run.checks().stream().map(VerifyRun.Check::exitCode).toList());
        assertFalse(run.timedOut());
    }
}
