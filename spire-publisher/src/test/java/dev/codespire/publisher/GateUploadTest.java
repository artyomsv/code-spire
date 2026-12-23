package dev.codespire.publisher;

import dev.codespire.workspace.PublishRepo;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The gate sends a finished build to the store, and its own answer is the same whatever the store does. */
class GateUploadTest extends StoredHandoffCase {

    /** The budget asks nothing here, and the gate has a grace of five seconds. */
    private static final Duration A_HANG_ENDS_WITHIN = Duration.ofSeconds(20);

    private static final PublicationPolicy FOR_THE_STORE = PublicationPolicy.held().forAStore();

    private static final String STORE_FAILED = "{\"event\":\"store_failed\",\"cause\":\"";

    @Test
    void theProvedBundleIsSentAfterTheCheckpointIsPrinted() throws Exception {
        git.commitAndBundle("two.txt", "TEST two");

        assertEquals(0, gate(FOR_THE_STORE, upload()), output());

        assertEquals(List.of("checkpoint", "checkpoint", "gate_done", "store_bundle", "stored", "checkpoint", "gate_done"),
                events());
        List<String> lines = output().lines().toList();
        assertTrue(lines.get(1).contains("\"head\":\"" + git.agentHead()), output());
        assertEquals("{\"event\":\"gate_done\",\"head\":\"" + git.agentHead() + "\"}", lines.get(2));
        assertEquals("{\"event\":\"stored\",\"bytes\":" + store.objects.get(OBJECT).length + "}", lines.get(4));
        Path read = dir.resolve("read");
        StoredHandoff.fetch(download(), new StoredHandoff.Wanted(git.agentHead(), read));
        assertArrayEquals(Files.readAllBytes(git.handoff.resolve("2.bundle")),
                Files.readAllBytes(read.resolve(StoredHandoff.BUNDLE)));
        assertNoSecretInOutput();
    }

    /** The kubelet can begin a new log while the upload runs, and then only what follows the upload is read. */
    @Test
    void theAnswerIsThereAgainAfterTheUpload() throws Exception {
        Files.writeString(git.handoff.resolve(HandoffFiles.STEP_SUMMARY), "{\"decisions\":[\"TEST decision\"]}");

        assertEquals(0, gate(FOR_THE_STORE, upload()), output());

        List<String> lines = output().lines().toList();
        int stored = events().indexOf("stored");
        assertEquals(List.of("step_summary", "checkpoint", "gate_done"), events().subList(0, 3));
        assertEquals(lines.subList(0, 3), lines.subList(stored + 1, lines.size()));
    }

    /** The pod's disk has room for one of the two phases. */
    @Test
    void theFilesOfTheProofAreGoneWhenTheUploadStarts() throws Exception {
        PublisherConfig config = config(List.of());
        try (PublishRepo clone = PublishRepo.cloneBranch(git.originUri(), "main", dir.resolve("clone"), null);
             StoreBundle bundle = StoreBundle.of(config, FOR_THE_STORE, clone)) {
            bundle.report(git.agentHead(), new OutcomeWriter(stdout));
            assertEquals(1, copiesOfTheProof(), "this test looks in the wrong place");
        }
        List<Long> duringTheUpload = new CopyOnWriteArrayList<>();
        store.onRequest = () -> duringTheUpload.add(copiesOfTheProof());

        assertEquals(0, gate(FOR_THE_STORE, upload()), output());

        assertEquals(List.of(0L), duringTheUpload);
    }

    /** The copies of this test's own bundle: other tests may prove theirs meanwhile. */
    private long copiesOfTheProof() {
        try (Stream<Path> files = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
            byte[] ours = Files.readAllBytes(git.handoff.resolve("1.bundle"));
            return files.filter(file -> file.getFileName().toString().startsWith("spire-proof-"))
                    .filter(proof -> holds(proof, ours)).count();
        } catch (IOException unreadable) {
            throw new UncheckedIOException(unreadable);
        }
    }

    private static boolean holds(Path proof, byte[] bundle) {
        try {
            return Arrays.equals(bundle, Files.readAllBytes(proof.resolve("incoming.bundle")));
        } catch (IOException none) {
            return false;
        }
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

        assertTimeoutPreemptively(A_HANG_ENDS_WITHIN, () -> assertReadyWithout(env, StoreUnavailableException.NO_TIME));
    }

    @Test
    void aGateWithNoTimeLeftSendsNothing() throws Exception {
        Map<String, String> env = upload();
        env.put(StoreBudget.VARIABLE, "0");

        assertReadyWithout(env, StoreUnavailableException.NO_TIME);

        assertEquals(0, store.requests);
    }

    /** The pod was made late, or started late: its seconds are left, and the worker's time is not. */
    @Test
    void aGateThatStartedAfterTheCutoffSendsNothing() throws Exception {
        Map<String, String> env = upload();
        env.put(StoreBudget.VARIABLE, "540");
        env.put(StoreBudget.UNTIL, "0");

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

    /** The run worker could not sign one, and no time is spent on a bundle that nobody sends. */
    @Test
    void aGateWithoutALinkIsReadyAndSaysNothingAboutAStore() throws Exception {
        Map<String, String> env = upload();
        env.remove(StoreSettings.PUT_URL);

        assertEquals(0, gate(FOR_THE_STORE, env), output());

        assertEquals(List.of("checkpoint", "gate_done"), events());
        assertEquals(0, store.requests);
    }

    @Test
    void aRefusedBuildAndABuildForTheDiskAreNotSent() throws Exception {
        assertEquals(1, PublisherMain.gateEnded(new PublisherMain.Gated(config(List.of("one.txt")), FOR_THE_STORE,
                GateUpload.startedNow(upload())), new OutcomeWriter(stdout)));
        assertFalse(output().contains("gate_done"), output());
        assertEquals(0, gate(PublicationPolicy.held(), upload()), output());

        assertEquals(0, store.requests);
    }

    /** The name of each line, in order. */
    private List<String> events() {
        return output().lines().map(line -> line.split("\"")[3]).toList();
    }

    /** Exit 0, the checkpoint and its last word: what the run worker calls ready. */
    private void assertReadyWithout(Map<String, String> env, String cause) throws Exception {
        captured.reset();
        assertEquals(0, gate(FOR_THE_STORE, env), output());

        List<String> lines = output().lines().toList();
        int end = lines.size();
        assertTrue(lines.getFirst().contains("\"event\":\"checkpoint\",\"head\":\"" + git.agentHead()), output());
        assertEquals("gate_done", events().get(1), "it is done before it tries: " + output());
        assertEquals(STORE_FAILED + cause + "\"}", lines.get(end - 3), output());
        assertEquals(lines.subList(0, 2), lines.subList(end - 2, end));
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
