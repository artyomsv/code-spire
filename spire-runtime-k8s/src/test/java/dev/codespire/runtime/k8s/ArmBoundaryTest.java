package dev.codespire.runtime.k8s;

import dev.codespire.runtime.LaneWork;
import dev.codespire.runtime.LogChannel;
import dev.codespire.runtime.RuntimeCallFailedException;
import dev.codespire.runtime.SignInRuntime;
import dev.codespire.runtime.UnitNotStartedException;
import io.fabric8.kubernetes.client.ConfigBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What reaches the worker when the API server cannot be reached: an exception of the SPI that names the call and the
 * answer, with no cause and no suppressed exception, so the worker's log of it carries no endpoint and no raw reply.
 * The client points at a closed port, so fabric8's own message would name it.
 */
class ArmBoundaryTest {

    private static final String DEAD_ENDPOINT = "127.0.0.1:1";

    private final KubernetesClient client = new KubernetesClientBuilder().withConfig(new ConfigBuilder()
            .withMasterUrl("http://" + DEAD_ENDPOINT).withRequestRetryBackoffLimit(0)
            .withNamespace(PodFixtures.CONFIG.namespace()).build()).build();

    private final KubernetesRunRuntime runtime = new KubernetesRunRuntime(client, PodFixtures.CONFIG,
            new RegistryImageReader(HttpClient.newHttpClient(), null));

    private final KubernetesSignInRuntime signIn = new KubernetesSignInRuntime(client, PodFixtures.CONFIG);

    @AfterEach
    void close() {
        client.close();
    }

    /** A first build is held on its own claim, and one that continues another run reads that run's claim. */
    @Test
    void theArmRunsEveryKindOfBuildLaneWork() {
        for (LaneWork work : LaneWork.values()) {
            assertEquals(Optional.empty(), runtime.refusalOf(work), work.name());
        }
    }

    /** A build here had no internet before a repository asked for it, so nothing may open one by itself. */
    @Test
    void aBuildWithNoInternetSettingGetsNone() {
        org.junit.jupiter.api.Assertions.assertFalse(runtime.keepsInstalledInternet());
    }

    /** A held unit carries its hold from its first object, so neither door takes the other's unit. No object is made. */
    @Test
    void aHeldUnitIsMadeOnlyWithAHoldAndAHoldOnlyForAHeldUnit() {
        dev.codespire.runtime.UnitRefusedException refused = org.junit.jupiter.api.Assertions.assertThrows(
                dev.codespire.runtime.UnitRefusedException.class, () -> runtime.create(TestUnits.held(PodFixtures.RUN)));
        assertEquals(UnitRefusals.HELD_NEEDS_A_HOLD, refused.detail());
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> runtime.createHeld(
                TestUnits.pushing(PodFixtures.RUN), new dev.codespire.runtime.PublicationKey("c".repeat(64))));
    }

    /** Every message in the chain, causes and suppressed exceptions included. */
    private static List<String> chainOf(Throwable thrown) {
        List<String> messages = new ArrayList<>();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        List<Throwable> pending = new ArrayList<>(List.of(thrown));
        while (!pending.isEmpty()) {
            Throwable next = pending.removeLast();
            if (next == null || !seen.add(next)) {
                continue;
            }
            messages.add(next.getClass().getName() + ": " + next.getMessage());
            pending.add(next.getCause());
            pending.addAll(List.of(next.getSuppressed()));
        }
        return messages;
    }

    private static void assertNeutral(Throwable thrown) {
        for (String message : chainOf(thrown)) {
            assertTrue(!message.contains(DEAD_ENDPOINT) && !message.contains("http"), message);
            assertTrue(!message.startsWith("io.fabric8"), message);
        }
    }

    private static RuntimeCallFailedException callFailure(Executable call) {
        RuntimeCallFailedException failed = assertThrows(RuntimeCallFailedException.class, call);
        assertTrue(failed.getMessage().endsWith("the API server could not be reached"), failed.getMessage());
        assertEquals(1, chainOf(failed).size(), "no cause and no suppressed exception: " + chainOf(failed));
        return failed;
    }

    @Test
    void aFailedDiscoveryNamesTheCallNotTheEndpoint() {
        assertNeutral(callFailure(runtime::discoverUnits));
    }

    @Test
    void aFailedDestroyNamesTheCallNotTheEndpoint() {
        assertNeutral(callFailure(() -> runtime.destroy(MockUnits.handle("TEST-run-destroy"))));
    }

    @Test
    void aFailedCancelNamesEveryStepNotTheEndpoint() {
        RuntimeCallFailedException failed = callFailure(() -> runtime.cancel(MockUnits.handle("TEST-run-cancel")));

        assertNeutral(failed);
        assertTrue(failed.getMessage().contains("the anchor"), failed.getMessage());
        assertTrue(failed.getMessage().contains("the pod"), failed.getMessage());
        assertTrue(failed.getMessage().contains("the Secret"), failed.getMessage());
    }

    @Test
    void aFailedCreateNamesTheStepNotTheEndpoint() {
        UnitNotStartedException failed = assertInstanceOf(UnitNotStartedException.class, assertThrows(
                RuntimeException.class, () -> runtime.create(TestUnits.proxiedReview("TEST-run-create"))));

        assertEquals("could not create the anchor of run TEST-run-create: the API server could not be reached",
                failed.detail());
        assertNeutral(failed);
    }

    @Test
    void aFailedEgressReadNamesTheCallNotTheEndpoint() {
        assertNamedRead("egress-proxy", () -> runtime.egressOf(MockUnits.handle("TEST-run-egress")));
    }

    @Test
    void aFailedModelProxyReadNamesTheCallNotTheEndpoint() {
        assertNamedRead("model-proxy", () -> runtime.modelProxyOf(MockUnits.handle("TEST-run-model")));
    }

    /** A log read fails as fabric8's exception or as its HTTP client's; either way the worker sees only the call. */
    private static void assertNamedRead(String container, Executable read) {
        RuntimeCallFailedException failed = assertThrows(RuntimeCallFailedException.class, read);

        assertTrue(failed.getMessage().startsWith("could not read the " + container + " log of run TEST-run-"),
                failed.getMessage());
        assertEquals(1, chainOf(failed).size(), "no cause and no suppressed exception: " + chainOf(failed));
        assertNeutral(failed);
    }

    /** The cluster self-check's refusal is the worker's startup error: a reason and a detail, never fabric8's text. */
    @Test
    void aFailedSelfCheckNamesTheStepNotTheEndpoint() {
        ClusterNotFitException failed = assertThrows(ClusterNotFitException.class,
                () -> new ClusterSelfCheck(client, PodFixtures.CONFIG).verify(SelfCheckManifestsTest.WORKER));

        assertEquals(ClusterNotFitException.SELF_CHECK_UNFINISHED, failed.reason());
        assertEquals(1, chainOf(failed).size(), "no cause and no suppressed exception: " + chainOf(failed));
        assertNeutral(failed);
    }

    /** The watch fails with its HTTP client's exception, not fabric8's, whose message names the address. */
    @Test
    void aFailedAttachNamesTheCallNotTheEndpoint() {
        RuntimeCallFailedException failed = assertThrows(RuntimeCallFailedException.class,
                () -> runtime.attach(MockUnits.handle("TEST-run-attach"), LogChannel.AGENT, line -> { }));

        assertTrue(failed.getMessage().startsWith("could not follow the agent log of run TEST-run-attach"),
                failed.getMessage());
        assertEquals(1, chainOf(failed).size(), "no cause and no suppressed exception: " + chainOf(failed));
        assertNeutral(failed);
    }

    // ---- the sign-in arm ----

    @Test
    void aFailedSignInStartNamesTheCallNotTheEndpoint() {
        RuntimeCallFailedException failed = callFailure(
                () -> signIn.start(SignInMocks.spec("TEST-signin-start"), line -> { }, step -> { }));

        assertTrue(failed.getMessage().startsWith("could not create the sign-in pod signin-"), failed.getMessage());
        assertNeutral(failed);
    }

    @Test
    void aFailedSignInLookupNamesTheCallNotTheEndpoint() {
        assertNeutral(callFailure(() -> signIn.find("TEST-signin-find")));
        assertNeutral(callFailure(() -> signIn.discover(Duration.ZERO)));
    }

    @Test
    void aFailedSignInCancelNamesTheCallNotTheEndpoint() {
        assertNeutral(callFailure(() -> signIn.cancel(SignInMocks.handle("TEST-signin-cancel"))));
    }

    @Test
    void aSignInWaitThatCannotReadIsUnobservableByCodeOnly() {
        SignInRuntime.Exit exit = signIn.awaitExit(SignInMocks.handle("TEST-signin-wait"), Duration.ofSeconds(1));

        String detail = assertInstanceOf(SignInRuntime.Exit.Unobservable.class, exit).detail();
        assertTrue(detail.endsWith("the API server could not be reached"), detail);
        assertTrue(!detail.contains(DEAD_ENDPOINT) && !detail.contains("http"), detail);
    }

    /** destroy answers a boolean; whatever it answers here, nothing of fabric8 is thrown. */
    @Test
    void aFailedSignInDestroyThrowsNothing() {
        assertDoesNotThrow(() -> signIn.destroy(SignInMocks.handle("TEST-signin-destroy")));
    }
}
