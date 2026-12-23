package dev.codespire.publisher;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The gate sends a finished build to the store, and its own answer is the same whatever the store does. */
class GateUploadTest extends StoredHandoffCase {

    /** The budget asks nothing here, and the gate has a grace of five seconds. */
    private static final Duration A_HANG_ENDS_WITHIN = Duration.ofSeconds(20);

    private static final PublicationPolicy FOR_THE_STORE = PublicationPolicy.held().forAStore();

    @Test
    void theProvedBundleIsSentAfterTheCheckpointIsPrinted() throws Exception {
        git.commitAndBundle("two.txt", "TEST two");

        assertEquals(0, gate(FOR_THE_STORE, upload()), output());

        List<String> lines = output().lines().toList();
        assertTrue(lines.get(lines.size() - 3).contains("\"event\":\"checkpoint\",\"head\":\"" + git.agentHead()), output());
        assertTrue(lines.get(lines.size() - 2).contains("\"event\":\"store_bundle\""), output());
        assertEquals("{\"event\":\"stored\",\"bytes\":" + store.objects.get(OBJECT).length + "}", lines.getLast());
        Path read = dir.resolve("read");
        StoredHandoff.fetch(download(), new StoredHandoff.Wanted(git.agentHead(), read));
        assertArrayEquals(Files.readAllBytes(git.handoff.resolve("2.bundle")),
                Files.readAllBytes(read.resolve(StoredHandoff.BUNDLE)));
        assertNoSecretInOutput();
    }

    @Test
    void aStoreThatRefusesLeavesTheBuildReady() throws Exception {
        store.answer = 403;
        assertReadyWithout(upload(), StoreUnavailableException.ACCESS_DENIED);
        store.answer = 500;
        assertReadyWithout(upload(), StoreUnavailableException.OTHER);
    }

    @Test
    void aStoreThatNeverAnswersLeavesTheBuildReady() {
        store.silent = true;
        Map<String, String> env = upload();
        env.put(StoreBudget.VARIABLE, "3");

        assertTimeout(A_HANG_ENDS_WITHIN, () -> assertReadyWithout(env, StoreUnavailableException.NO_TIME));
    }

    @Test
    void aGateWithNoTimeLeftSendsNothing() throws Exception {
        Map<String, String> env = upload();
        env.put(StoreBudget.VARIABLE, "0");

        assertReadyWithout(env, StoreUnavailableException.NO_TIME);

        assertEquals(0, store.requests);
    }

    @Test
    void aBudgetThatIsNoNumberLeavesTheBuildReady() throws Exception {
        Map<String, String> env = upload();
        env.put(StoreBudget.VARIABLE, "TEST");

        assertReadyWithout(env, HandoffUpload.MISCONFIGURED);

        assertEquals(0, store.requests);
    }

    @Test
    void aGateWithoutALinkOnlyNamesTheBundle() throws Exception {
        Map<String, String> env = upload();
        env.remove(StoreSettings.PUT_URL);

        assertEquals(0, gate(FOR_THE_STORE, env), output());

        assertTrue(output().contains("store_bundle"), output());
        assertFalse(output().contains("store_failed"), output());
        assertEquals(0, store.requests);
    }

    @Test
    void aRefusedBuildAndABuildForTheDiskAreNotSent() throws Exception {
        assertEquals(1, PublisherMain.gateEnded(new PublisherMain.Gated(config(List.of("one.txt")), FOR_THE_STORE,
                GateUpload.startedNow(upload())), new OutcomeWriter(stdout)));
        assertEquals(0, gate(PublicationPolicy.held(), upload()), output());

        assertEquals(0, store.requests);
    }

    /** A name lookup, or a disk that stopped: nothing there asks the budget. What it says later is not the gate's word. */
    @Test
    void workThatHangsIsLeftAndSaysNothingLater() {
        CountDownLatch never = new CountDownLatch(1);

        assertTimeout(A_HANG_ENDS_WITHIN, () -> GateUpload.guarded(budget(Duration.ofMillis(50)), new OutcomeWriter(stdout),
                (limit, lines) -> {
                    lines.stored(1);
                    waitFor(never);
                }));

        assertEquals("{\"event\":\"store_failed\",\"cause\":\"no_time\"}", output().strip());
        never.countDown();
    }

    @Test
    void workThatRunsOutOfMemoryCostsOnlyTheStore() {
        GateUpload.guarded(budget(Duration.ofMinutes(1)), new OutcomeWriter(stdout), (limit, lines) -> {
            lines.stored(1);
            throw new OutOfMemoryError("TEST");
        });

        assertEquals("{\"event\":\"store_failed\",\"cause\":\"other\"}", output().strip());
    }

    private static StoreBudget budget(Duration whole) {
        return StoreBudget.of(whole, System::nanoTime);
    }

    private static void waitFor(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Exit 0 and the checkpoint: what the run worker calls ready. */
    private void assertReadyWithout(Map<String, String> env, String cause) throws Exception {
        captured.reset();
        assertEquals(0, gate(FOR_THE_STORE, env), output());

        assertTrue(output().contains("\"event\":\"checkpoint\",\"head\":\"" + git.agentHead()), output());
        assertTrue(output().strip().endsWith("{\"event\":\"store_failed\",\"cause\":\"" + cause + "\"}"), output());
        assertNoSecretInOutput();
    }

    private int gate(PublicationPolicy policy, Map<String, String> env) {
        OutcomeWriter outcome = new OutcomeWriter(stdout).hiding(StoreSettings.secretsIn(env));
        return PublisherMain.gateEnded(new PublisherMain.Gated(config(List.of()), policy, GateUpload.startedNow(env)), outcome);
    }

    private PublisherConfig config(List<String> protectedPaths) {
        return new PublisherConfig(git.originUri(), "main", git.base, "spire/TEST-gate", protectedPaths, 10_000_000L, null,
                git.handoff, null);
    }
}
