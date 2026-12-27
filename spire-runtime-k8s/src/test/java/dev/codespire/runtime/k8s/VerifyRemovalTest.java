package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.VerifyRun;
import dev.codespire.runtime.VerifyUnitSpec;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * What removes a verify's objects, and what leaves them. Every case asks a runtime that never ran the verify: the
 * worker's recovery removes the attempt of a worker that died, from the run and the attempt id alone.
 */
@EnableKubernetesMockClient(crud = true)
class VerifyRemovalTest {
    private static final String RUN = VerifyMocks.RUN;
    private static final String NAMESPACE = VerifyMocks.NAMESPACE;
    private static final RunHandle HANDLE = MockUnits.handle(RUN);
    private static final UUID PERMIT = UUID.fromString("00000000-0000-4000-8000-000000000005");
    private static final VerifyUnitSpec THIS = VerifyMocks.spec("TEST-one", "TEST-two");
    private static final VerifyUnitSpec OTHER =
            VerifyMocks.spec(VerifyMocks.OTHER_ATTEMPT, Duration.ofSeconds(60), "TEST-one");

    KubernetesClient client;
    KubernetesMockServer server;

    private HeldMocks held;
    private VerifyMocks verify;

    @BeforeEach
    void aParkedBuild() {
        held = new HeldMocks(client);
        verify = new VerifyMocks(client, server);
        held.seedParked(RUN);
    }

    private static void ignore(String line) {
        // A publisher's lines do not matter here.
    }

    private boolean anyOf(UUID attempt) {
        return verify.left().stream().anyMatch(name -> name.contains(VerifyNames.attempt(attempt)));
    }

    @Test
    void removingAnAttemptLeavesNothingOfItAndASecondRemovalDoesNothing() {
        verify.seedAttempt(THIS);
        verify.seedSecret(THIS);
        assertEquals(6, verify.left().size(), verify.left().toString());

        verify.units.runtime().removeVerify(HANDLE, VerifyMocks.ATTEMPT);

        assertEquals(List.of(), verify.left());
        assertEquals(HeldMocks.anchorAndClaim(RUN), held.left(RUN), "the build's own work went with its verify");
        assertDoesNotThrow(() -> verify.units.runtime().removeVerify(HANDLE, VerifyMocks.ATTEMPT));
    }

    @Test
    void removingOneAttemptLeavesAnother() {
        verify.seedAttempt(THIS);
        verify.seedAttempt(OTHER);

        verify.units.runtime().removeVerify(HANDLE, VerifyMocks.ATTEMPT);

        assertFalse(anyOf(VerifyMocks.ATTEMPT), verify.left().toString());
        assertEquals(5, verify.left().size(), "the other attempt lost an object: " + verify.left());
    }

    /** A removal that comes late, for an attempt that is over, while the next attempt prepares. */
    @Test
    void aLateRemovalOfOneAttemptLeavesTheCredentialOfAnother() {
        verify.seedAttempt(THIS);
        verify.seedSecret(THIS);
        verify.seedAttempt(OTHER);
        verify.seedSecret(OTHER);

        verify.units.runtime().removeVerify(HANDLE, VerifyMocks.ATTEMPT);

        assertNull(verify.secret(VerifyMocks.ATTEMPT));
        assertNotNull(verify.secret(VerifyMocks.OTHER_ATTEMPT), "the other attempt lost its credential");
    }

    /** Up to 0.3.6 every attempt of a run used one Secret; a worker replaced during a verify may have left it. */
    @Test
    void aNewAttemptRemovesTheSecretThatAnOlderVersionLeft() {
        String name = seedSharedSecret();
        CompletableFuture<VerifyRun> verifying = verify.verifying(THIS, () -> true);

        verify.units.awaitPod(VerifyMocks.preparePod());

        assertNull(client.secrets().inNamespace(NAMESPACE).withName(name).get());
        verify.prepareEnds(VerifyUnits.CHECKPOINT_MISSING);
        VerifyMocks.resultOf(verifying);
    }

    /** Recovery removes one attempt by its id, and then records that nothing of it is left. */
    @Test
    void removingAnAttemptOfAnOlderVersionTakesItsSharedSecret() {
        verify.seedAttempt(THIS);
        String name = seedSharedSecret();

        verify.units.runtime().removeVerify(HANDLE, VerifyMocks.ATTEMPT);

        assertNull(client.secrets().inNamespace(NAMESPACE).withName(name).get());
    }

    private String seedSharedSecret() {
        Secret shared = VerifyPods.secret(VerifyMocks.unit(THIS));
        String name = UnitNames.sharedVerifySecrets(RUN).getFirst();
        shared.getMetadata().setName(name);
        client.secrets().inNamespace(NAMESPACE).resource(shared).create();
        return name;
    }

    /** The other one may be newer, and at work: a worker that was slow must not take its credential and its pods. */
    @Test
    void anAttemptThatStartsLeavesAnotherOneAlone() {
        verify.seedAttempt(OTHER);
        verify.seedSecret(OTHER);
        List<String> ofTheOther = verify.left();
        assertFalse(ofTheOther.isEmpty(), "the case this test is for");
        CompletableFuture<VerifyRun> verifying = verify.verifying(THIS, () -> true);

        verify.units.awaitPod(VerifyMocks.preparePod());

        assertTrue(verify.left().containsAll(ofTheOther), verify.left().toString());
        assertNotNull(verify.secret(VerifyMocks.OTHER_ATTEMPT), "the other attempt lost its credential");
        verify.prepareEnds(VerifyUnits.CHECKPOINT_MISSING);
        assertEquals(VerifyRun.Prepare.CHECKPOINT_MISSING, VerifyMocks.resultOf(verifying).prepare());
    }

    /** A verify pod left on another node holds the claim, and the publisher pod would wait for the volume. */
    @Test
    void aPermitRemovesAVerifysLeftoversBeforeItMakesItsPublisher() throws Exception {
        verify.seedAttempt(THIS);
        verify.seedSecret(THIS);
        CompletableFuture<Finalization> publishing = CompletableFuture.supplyAsync(() -> verify.units.runtime()
                .publishHeld(HANDLE, HeldMocks.BINDING, PERMIT, TestUnits.permitted(RUN), VerifyRemovalTest::ignore, () -> true));

        verify.units.awaitPod(UnitNames.publisherPod(RUN));

        assertEquals(List.of(), verify.left());
        verify.units.setStatus(UnitNames.publisherPod(RUN), new MockUnits.Status("Succeeded", null,
                List.of(MockUnits.ended(PodSupport.SEAL, 0)), List.of(MockUnits.ended(PublisherPod.PUBLISHER, 0))));
        assertNotNull(publishing.get(60, TimeUnit.SECONDS));
    }

    /** Nothing exists of the publication yet, so the permit stays free and is tried again. */
    @Test
    void aPermitIsNotMarkedWhileALeftoverCannotBeRemoved() {
        verify.seedAttempt(THIS);
        server.expect().delete().withPath("/api/v1/namespaces/" + NAMESPACE + "/pods/" + VerifyMocks.checksPod())
                .andReturn(403, new StatusBuilder().withCode(403).withReason("Forbidden").build()).always();

        Finalization end = verify.units.runtime().publishHeld(HANDLE, HeldMocks.BINDING, PERMIT,
                TestUnits.permitted(RUN), VerifyRemovalTest::ignore, () -> true);

        assertFalse(end.salvaged());
        assertTrue(UnitAnchor.permitOf(verify.units.anchorOf(RUN)).isEmpty(), "the permit was marked with a leftover");
        assertNull(verify.pod(UnitNames.publisherPod(RUN)));
    }

    /** Another worker took the attempt over, and may check the build again: what is there is not this attempt's to remove. */
    @Test
    void aCheckThatMayNotGoOnRemovesAndMakesNothing() {
        verify.seedAttempt(OTHER);
        List<String> before = verify.left();
        assertFalse(before.isEmpty(), "the case this test is for");

        VerifyRun run = VerifyMocks.resultOf(verify.verifying(THIS, () -> false));

        assertEquals(VerifyRun.Prepare.FAILED, run.prepare());
        assertFalse(run.timedOut());
        assertEquals(before, verify.left());
    }

    /** The one that took it over deletes the claim, so a pod that is made now would never start. */
    @Test
    void aCheckThatLostItsRowAfterItsClaimMakesNoCredentialAndNoPod() {
        AtomicInteger questions = new AtomicInteger();

        VerifyRun run = VerifyMocks.resultOf(verify.verifying(THIS, () -> questions.incrementAndGet() <= 2));

        assertEquals(VerifyRun.Prepare.FAILED, run.prepare());
        assertEquals(1, verify.left().size(), verify.left().toString());
        assertTrue(verify.left().getFirst().startsWith("PersistentVolumeClaim/"), verify.left().toString());
        assertNull(verify.secret());
    }

    /** It was taken over while it removed what was left, which can take a minute. */
    @Test
    void aCheckThatLostItsRowDuringTheRemovalMakesNothing() {
        AtomicBoolean asked = new AtomicBoolean();

        VerifyRun run = VerifyMocks.resultOf(
                verify.verifying(THIS, () -> !asked.getAndSet(true)));

        assertEquals(VerifyRun.Prepare.FAILED, run.prepare());
        assertEquals(List.of(), verify.left());
    }

    /** A hold or a cancel of the build can reach a verify that is running. */
    @Test
    void aCancelTakesTheVerifyCredentialAndLeavesTheVerifyPods() {
        verify.seedAttempt(THIS);
        verify.seedSecret(THIS);

        verify.units.runtime().cancel(HANDLE);

        assertNull(verify.secret(), "a cancel left a credential that can push");
        assertNotNull(verify.pod(VerifyMocks.preparePod()));
        assertNotNull(verify.pod(VerifyMocks.checksPod()));
    }

    /** The arm may not list Secrets, so the attempts are read from their claims, and a park finds each one's Secret. */
    @Test
    void aParkTakesTheCredentialOfEveryAttempt() {
        verify.seedAttempt(THIS);
        verify.seedSecret(THIS);
        verify.seedAttempt(OTHER);
        verify.seedSecret(OTHER);

        verify.units.runtime().park(HANDLE);

        assertNull(verify.secret(VerifyMocks.ATTEMPT));
        assertNull(verify.secret(VerifyMocks.OTHER_ATTEMPT));
    }

    @Test
    void aReleaseOfTheBuildRemovesWhatAVerifyLeft() {
        verify.seedAttempt(THIS);
        verify.seedSecret(THIS);

        verify.units.runtime().destroyHeld(HANDLE, HeldMocks.BINDING);

        assertEquals(List.of(), verify.left());
        assertEquals(List.of(), held.left(RUN));
    }
}
