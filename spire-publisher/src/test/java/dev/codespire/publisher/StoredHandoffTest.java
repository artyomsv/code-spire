package dev.codespire.publisher;

import dev.codespire.encryption.KeptWorkCipher;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the commands that read a finished build say when the build store does not help. */
class StoredHandoffTest extends StoredHandoffCase {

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
        PublisherMain.Permitted publication = new PublisherMain.Permitted(config, permit);

        assertEquals(VerifyPrepareMain.CHECKPOINT_MISSING,
                PublisherMain.publishPermitted(download(), publication, new OutcomeWriter(stdout)));
        store.answer = 403;
        assertEquals(ANY_FAILURE, PublisherMain.publishPermitted(download(), publication, new OutcomeWriter(stdout)));
        assertEquals("", git.out(git.bare, "git", "branch", "--list", "spire/*"));

        store.answer = 0;
        assertEquals(0, HandoffStoreMain.run(upload(), stdout));
        assertEquals(0, PublisherMain.publishPermitted(download(), publication, new OutcomeWriter(stdout)), output());
        assertEquals(head, git.out(git.bare, "git", "rev-parse", "refs/heads/spire/TEST"));
    }

    /** The end of a permit stops a delivery for good, and a silent store must not be the reason for that. */
    @Test
    void aSilentStoreEndsBeforeThePermitAndNotWithIt() throws Exception {
        store.silent = true;
        // 300 seconds of life keep 45 in reserve, so 2 to 3 seconds are left to read in.
        Instant end = Instant.now().plusSeconds(48);

        assertEquals(ANY_FAILURE, publishedBefore(end, Duration.ofSeconds(300)));

        assertTrue(Instant.now().isBefore(end.minusSeconds(30)), "it waited into the reserve");
        assertEquals(1, store.requests);
        assertTrue(output().contains("\"cause\":\"" + StoredHandoff.UNAVAILABLE + "\""), output());
        assertTrue(output().contains(StoreUnavailableException.NO_TIME), output());
        assertFalse(output().contains("PUBLICATION_PERMIT_EXPIRED"), output());
    }

    @Test
    void aPermitWithNothingLeftToReadInAsksNoStore() throws Exception {
        assertEquals(ANY_FAILURE, publishedBefore(Instant.now().plusSeconds(40), Duration.ofSeconds(300)));

        assertEquals(0, store.requests);
        assertTrue(output().contains(StoreUnavailableException.NO_TIME), output());
    }

    /** The shortest permit in use lives 30 seconds. A fixed reserve would leave it nothing. */
    @Test
    void aShortPermitStillHasTimeToRead() throws Exception {
        assertEquals(0, HandoffStoreMain.run(upload(), stdout));

        assertEquals(0, publishedBefore(Instant.now().plusSeconds(30), Duration.ofSeconds(30)), output());
    }

    private int publishedBefore(Instant end, Duration life) throws Exception {
        PublisherConfig config = new PublisherConfig(git.originUri(), "main", git.base, "spire/TEST", List.of(), 1 << 20,
                null, dir.resolve("publish-bundles"), null);
        PublicationPolicy permit = PublicationPolicy.permitted(git.agentHead(), end.minus(life), end, Clock.systemUTC());
        return PublisherMain.publishPermitted(download(), new PublisherMain.Permitted(config, permit), new OutcomeWriter(stdout));
    }

    /** Every reader has the same boundary: a wrong setting of the store is not a failed clone. */
    @Test
    void aWrongSettingOfTheStoreIsNamedAsTheStoreByEveryReader() throws Exception {
        for (String name : List.of(StoreSettings.KEY, StoreSettings.RUN)) {
            Map<String, String> env = readerEnv("SPIRE_CHECKPOINT_DIR", dir.resolve("start-bundles"));
            env.remove(name);
            captured.reset();

            assertEquals(ANY_FAILURE, CloneMain.run(env, stdout));

            assertTrue(output().contains("\"cause\":\"" + StoredHandoff.UNAVAILABLE + "\""), output());
            assertFalse(output().contains("CLONE_FAILED"), output());
        }
    }

    /** The cipher hides why a read failed, so the time is asked again. */
    @Test
    void theEndOfTheTimeIsNoDamagedObject() throws Exception {
        assertEquals(0, HandoffStoreMain.run(upload(), stdout));
        Path sealed = Files.write(dir.resolve("TEST-sealed"), store.objects.get(OBJECT));
        for (int reads = 1; reads <= 2; reads++) {
            long[] asked = {0};
            StoreBudget budget = StoreBudget.of(Duration.ofNanos(reads), () -> asked[0]++);

            StoreUnavailableException over = assertThrows(StoreUnavailableException.class, () -> StoredHandoff.opened(
                    new KeptWorkCipher(key, RUN), sealed, new StoredHandoff.Limits(1 << 20, budget)));

            assertEquals(StoreUnavailableException.NO_TIME, over.why());
        }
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
}
