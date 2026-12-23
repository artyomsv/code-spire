package dev.codespire.publisher;

import dev.codespire.encryption.KeptWorkCipher;
import dev.codespire.workspace.PublishRepo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the commands of the publisher image do with the build store, and what they say when it does not help. */
class StoredHandoffTest {

    private static final String RUN = "TEST-run-1";
    private static final String OBJECT = "TEST-object";
    private static final int ANY_FAILURE = 1;

    @TempDir
    Path dir;

    private final ByteArrayOutputStream captured = new ByteArrayOutputStream();
    private final PrintStream stdout = new PrintStream(captured, true, StandardCharsets.UTF_8);
    private final String key = KeptWorkCipher.newKey();
    private StoreServer store;
    private GitFixture git;

    @BeforeEach
    void start() throws Exception {
        store = new StoreServer();
        git = new GitFixture(dir);
        git.commitAndBundle("one.txt", "TEST one");
    }

    @AfterEach
    void stop() {
        PublishRepo.releaseAllPackWindows();
        store.close();
    }

    @Test
    void theCommandStoresTheBuildAndNamesItsSize() throws Exception {
        assertEquals(0, HandoffStoreMain.run(upload(), stdout), output());

        assertEquals("{\"event\":\"stored\",\"bytes\":" + store.objects.get(OBJECT).length + "}", output().strip());
        String sent = new String(store.objects.get(OBJECT), StandardCharsets.ISO_8859_1);
        assertFalse(sent.contains("git bundle"), "the store must not get a readable bundle");
    }

    @Test
    void theBundleWithTheReadyCommitIsSentAndNotANewerOne() throws Exception {
        String ready = git.agentHead();
        byte[] wanted = Files.readAllBytes(git.handoff.resolve("1.bundle"));
        git.commitAndBundle("two.txt", "TEST two");
        Map<String, String> env = upload();
        env.put(StoreSettings.HEAD, ready);

        assertEquals(0, HandoffStoreMain.run(env, stdout), output());

        Path read = dir.resolve("read");
        StoredHandoff.fetch(download(), new StoredHandoff.Wanted(ready, read));
        assertArrayEquals(wanted, Files.readAllBytes(read.resolve(StoredHandoff.BUNDLE)));
    }

    @Test
    void aBuildWithoutTheReadyCommitIsNotStored() throws Exception {
        Map<String, String> env = upload();
        env.put(StoreSettings.HEAD, "c".repeat(40));

        assertStoreFailed(env, HandoffUpload.BUNDLE_MISSING);
        assertEquals(0, store.requests);
    }

    @Test
    void aBundleOverTheCapIsNotStored() throws Exception {
        Map<String, String> env = upload();
        env.put("SPIRE_BUNDLE_MAX_BYTES", "10");

        assertStoreFailed(env, HandoffUpload.BUNDLE_TOO_LARGE);
        assertEquals(0, store.requests);
    }

    /** The agent owns the handoff: a link there could name any file of this container. */
    @Test
    void aLinkInTheHandoffIsNotStored() throws Exception {
        Path outside = dir.resolve("outside.bundle");
        Files.move(git.handoff.resolve("1.bundle"), outside);
        try {
            Files.createSymbolicLink(git.handoff.resolve("1.bundle"), outside);
        } catch (IOException | UnsupportedOperationException noPrivilege) {
            Assumptions.abort("this machine cannot create a symlink: " + noPrivilege.getMessage());
        }

        assertStoreFailed(upload(), HandoffUpload.BUNDLE_MISSING);
        assertEquals(0, store.requests);
    }

    @Test
    void aRefusedUploadSaysWhyAndNoSecret() throws Exception {
        store.answer = 403;
        assertStoreFailed(upload(), StoreUnavailableException.ACCESS_DENIED);
        store.answer = 500;
        assertStoreFailed(upload(), StoreUnavailableException.OTHER);
        store.answer = 307;
        assertStoreFailed(upload(), StoreUnavailableException.OTHER);
    }

    @Test
    void anUploadStopsAtTheEndOfItsTime() throws Exception {
        store.silent = true;
        Map<String, String> env = upload();
        env.put(StoreBudget.VARIABLE, "1");

        assertTimeout(Duration.ofSeconds(20), () -> assertStoreFailed(env, StoreUnavailableException.NO_TIME));
    }

    @Test
    void anUploadWithNoTimeLeftSendsNothing() throws Exception {
        long[] now = {0};
        StoreBudget budget = StoreBudget.of(Duration.ofSeconds(5), () -> now[0]);
        now[0] = Duration.ofSeconds(5).toNanos();
        assertThrows(StoreUnavailableException.class, budget::left);

        assertFalse(new HandoffUpload(upload(), budget).run(git.agentHead(), new OutcomeWriter(stdout)));

        assertEquals("{\"event\":\"store_failed\",\"cause\":\"no_time\"}", output().strip());
        assertEquals(0, store.requests);
    }

    @Test
    void aWrongSettingIsNamedButNotQuoted() throws Exception {
        for (String name : List.of(StoreSettings.PUT_URL, StoreSettings.KEY, StoreSettings.RUN, StoreSettings.HEAD)) {
            Map<String, String> env = upload();
            env.remove(name);
            assertStoreFailed(env, HandoffUpload.MISCONFIGURED);
        }
        Map<String, String> notALink = upload();
        notALink.put(StoreSettings.PUT_URL, "ftp://store.invalid/TEST");
        assertStoreFailed(notALink, HandoffUpload.MISCONFIGURED);
    }

    /** The checkpoint is called missing only when the store says that it is. */
    @Test
    void onlyNotFoundIsAMissingCheckpoint() {
        assertEveryReaderSays(VerifyPrepareMain.CHECKPOINT_MISSING, "CHECKPOINT_MISSING");
    }

    @Test
    void aRefusalIsNotAMissingCheckpoint() throws Exception {
        assertEquals(0, HandoffStoreMain.run(upload(), stdout));
        store.answer = 403;
        assertEveryReaderSays(ANY_FAILURE, StoredHandoff.UNAVAILABLE);
        store.answer = 503;
        assertEveryReaderSays(ANY_FAILURE, StoredHandoff.UNAVAILABLE);
    }

    @Test
    void noAnswerIsNotAMissingCheckpoint() {
        store.silent = true;
        Map<String, String> env = download();
        env.put(StoreBudget.VARIABLE, "1");

        assertEquals(ANY_FAILURE, fetchedBy(env));
        store.close();
        assertEquals(ANY_FAILURE, fetchedBy(download()));

        assertFalse(output().contains("CHECKPOINT_MISSING"), output());
        assertNoSecretInOutput();
    }

    @Test
    void aChangedObjectIsNotAMissingCheckpoint() {
        assertEquals(0, HandoffStoreMain.run(upload(), stdout));
        byte[] object = store.objects.get(OBJECT);
        object[object.length - 1] ^= 1;

        assertEveryReaderSays(ANY_FAILURE, StoredHandoff.UNAVAILABLE);
        assertTrue(output().contains(StoreUnavailableException.NOT_DECRYPTED), output());
        assertFalse(Files.exists(dir.resolve("read")), "what did not decrypt must not reach a reader");
    }

    @Test
    void theObjectOfAnotherRunIsRefused() {
        assertEquals(0, HandoffStoreMain.run(upload(), stdout));
        Map<String, String> env = download();
        env.put(StoreSettings.RUN, "TEST-run-2");

        assertEquals(ANY_FAILURE, fetchedBy(env));
        assertTrue(output().contains(StoredHandoff.UNAVAILABLE), output());
    }

    @Test
    void anObjectOverTheCapIsNotRead() {
        store.objects.put(OBJECT, new byte[4096]);
        Map<String, String> env = download();
        env.put("SPIRE_BUNDLE_MAX_BYTES", "1024");

        assertEquals(ANY_FAILURE, fetchedBy(env));
        assertTrue(output().contains(StoreUnavailableException.WRONG_SIZE), output());
        assertFalse(output().contains("CHECKPOINT_MISSING"), output());
    }

    /** Without a size, an answer that was cut looks whole. */
    @Test
    void anObjectOfAnUnsaidSizeIsNotRead() {
        assertEquals(0, HandoffStoreMain.run(upload(), stdout));
        store.sizeUnsaid = true;

        assertEquals(ANY_FAILURE, fetchedBy(download()));
        assertTrue(output().contains(StoreUnavailableException.WRONG_SIZE), output());
    }

    @Test
    void withoutALinkTheDiskIsRead() throws Exception {
        assertEquals(0, fetchedBy(Map.of()));

        assertEquals(0, store.requests);
        assertFalse(Files.exists(dir.resolve("read")));
    }

    @Test
    void theInitContainersReadTheStoreBeforeTheyClone() throws Exception {
        assertEquals(0, HandoffStoreMain.run(upload(), stdout));
        Path verify = dir.resolve("verify-bundles");
        Path start = dir.resolve("start-bundles");

        VerifyPrepareMain.run(readerEnv("SPIRE_HANDOFF_DIR", verify), stdout);
        CloneMain.run(readerEnv("SPIRE_CHECKPOINT_DIR", start), stdout);

        assertTrue(Files.exists(verify.resolve(StoredHandoff.BUNDLE)), output());
        assertTrue(Files.exists(start.resolve(StoredHandoff.BUNDLE)), output());
        assertNoSecretInOutput();
    }

    @Test
    void theInitContainersNameAMissingObject() throws Exception {
        assertEquals(VerifyPrepareMain.CHECKPOINT_MISSING,
                VerifyPrepareMain.run(readerEnv("SPIRE_HANDOFF_DIR", dir.resolve("verify-bundles")), stdout));
        assertEquals(VerifyPrepareMain.CHECKPOINT_MISSING,
                CloneMain.run(readerEnv("SPIRE_CHECKPOINT_DIR", dir.resolve("start-bundles")), stdout));
        store.answer = 403;
        assertEquals(ANY_FAILURE, CloneMain.run(readerEnv("SPIRE_CHECKPOINT_DIR", dir.resolve("start-bundles")), stdout));
        assertTrue(output().contains(StoredHandoff.UNAVAILABLE), output());
        assertNoSecretInOutput();
    }

    @Test
    void thePermittedPublisherReadsTheStoreAndPushesNothingWithoutIt() throws Exception {
        String head = git.agentHead();
        PublisherConfig config = new PublisherConfig(git.originUri(), "main", git.base, "spire/TEST", List.of(), 1 << 20,
                null, dir.resolve("publish-bundles"), null);
        Instant now = Instant.now();
        PublicationPolicy permit = PublicationPolicy.permitted(head, now, now.plusSeconds(600), Clock.systemUTC());

        assertEquals(VerifyPrepareMain.CHECKPOINT_MISSING,
                PublisherMain.publishPermitted(download(), config, permit, new OutcomeWriter(stdout)));
        store.answer = 403;
        assertEquals(ANY_FAILURE, PublisherMain.publishPermitted(download(), config, permit, new OutcomeWriter(stdout)));
        assertEquals("", git.out(git.bare, "git", "branch", "--list", "spire/*"));

        store.answer = 0;
        assertEquals(0, HandoffStoreMain.run(upload(), stdout));
        assertEquals(0, PublisherMain.publishPermitted(download(), config, permit, new OutcomeWriter(stdout)), output());
        assertEquals(head, git.out(git.bare, "git", "rev-parse", "refs/heads/spire/TEST"));
    }

    private Map<String, String> upload() {
        try {
            return new HashMap<>(Map.of(StoreSettings.PUT_URL, store.link(OBJECT), StoreSettings.KEY, key,
                    StoreSettings.RUN, RUN, StoreSettings.HEAD, git.agentHead(),
                    HandoffDirectory.VARIABLE, git.handoff.toString()));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, String> download() {
        return new HashMap<>(Map.of(StoreSettings.GET_URL, store.link(OBJECT), StoreSettings.KEY, key,
                StoreSettings.RUN, RUN));
    }

    /** The forge does not exist, so the clone after the download fails; the download is what is tested. */
    private Map<String, String> readerEnv(String directoryName, Path directory) throws Exception {
        Map<String, String> env = download();
        env.putAll(Map.of("SPIRE_REMOTE_URI", "https://forge.invalid/TEST/TEST.git", "SPIRE_BRANCH", "spire/TEST",
                "SPIRE_BASE_COMMIT", git.base, "SPIRE_CHECKPOINT_HEAD", git.agentHead(),
                "SPIRE_CLONE_USERNAME", "TEST-user", "SPIRE_CLONE_SECRET", "TEST-secret-value",
                "SPIRE_BUNDLE_MAX_BYTES", "1048576", "SPIRE_WORKSPACE_DIR", dir.resolve("workspace").toString(),
                directoryName, directory.toString()));
        return env;
    }

    private int fetchedBy(Map<String, String> env) {
        return StoredHandoff.fetchOrReport(env, new StoredHandoff.Wanted("c".repeat(40), dir.resolve("read")),
                new OutcomeWriter(stdout));
    }

    private void assertEveryReaderSays(int exit, String cause) {
        captured.reset();
        assertEquals(exit, fetchedBy(download()));
        assertTrue(output().contains("\"cause\":\"" + cause + "\""), output());
        assertNoSecretInOutput();
    }

    private void assertStoreFailed(Map<String, String> env, String cause) throws Exception {
        captured.reset();
        assertEquals(1, HandoffStoreMain.run(env, stdout));
        assertEquals("{\"event\":\"store_failed\",\"cause\":\"" + cause + "\"}", output().strip());
        assertFalse(leftovers(), "no encrypted or plain copy stays behind");
    }

    private static boolean leftovers() throws IOException {
        try (Stream<Path> files = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
            return files.anyMatch(file -> file.getFileName().toString().startsWith("spire-store-"));
        }
    }

    private void assertNoSecretInOutput() {
        assertFalse(output().contains("X-Amz-Signature"), output());
        assertFalse(output().contains(StoreServer.SIGNATURE), output());
        assertFalse(output().contains(key), "the data key is in the output");
    }

    private String output() {
        return captured.toString(StandardCharsets.UTF_8);
    }
}
