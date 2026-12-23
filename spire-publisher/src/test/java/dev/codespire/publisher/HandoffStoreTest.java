package dev.codespire.publisher;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/** What {@code spire-handoff-store} sends, and what it says when it cannot. */
class HandoffStoreTest extends StoredHandoffCase {

    @Test
    void theCommandStoresTheBuildAndNamesItsSize() throws Exception {
        assertEquals(0, HandoffStoreMain.run(upload(), stdout), output());

        assertEquals("{\"event\":\"stored\",\"bytes\":" + store.objects.get(OBJECT).length + "}", output().strip());
        String sent = new String(store.objects.get(OBJECT), StandardCharsets.ISO_8859_1);
        assertFalse(sent.contains("git bundle"), "the store must not get a readable bundle");
    }

    @Test
    void theProvedBundleIsSentAndNotANewerOne() throws Exception {
        String ready = git.agentHead();
        byte[] wanted = Files.readAllBytes(git.handoff.resolve("1.bundle"));
        git.commitAndBundle("two.txt", "TEST two");

        assertEquals(0, HandoffStoreMain.run(upload(), stdout), output());

        Path read = dir.resolve("read");
        StoredHandoff.fetch(download(), new StoredHandoff.Wanted(ready, read));
        assertArrayEquals(wanted, Files.readAllBytes(read.resolve(StoredHandoff.BUNDLE)));
    }

    @Test
    void aBuildWithoutTheProvedBundleIsNotStored() throws Exception {
        Map<String, String> env = upload();
        env.put(StoreSettings.BUNDLE, "c".repeat(64));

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

        assertTimeoutPreemptively(Duration.ofSeconds(20), () -> assertStoreFailed(env, StoreUnavailableException.NO_TIME));
    }

    @Test
    void anUploadWithNoTimeLeftSendsNothing() throws Exception {
        long[] now = {0};
        StoreBudget budget = StoreBudget.of(Duration.ofSeconds(5), () -> now[0]);
        now[0] = Duration.ofSeconds(5).toNanos();
        assertThrows(StoreUnavailableException.class, budget::left);

        assertFalse(new HandoffUpload(upload(), budget).run(upload().get(StoreSettings.BUNDLE), new OutcomeWriter(stdout)));

        assertEquals("{\"event\":\"store_failed\",\"cause\":\"no_time\"}", output().strip());
        assertEquals(0, store.requests);
    }

    /** The time ends inside the local work, before a request is made: in the search, the copy or the encryption. */
    @Test
    void localWorkStopsAtTheEndOfTheTimeToo() throws Exception {
        for (int asks = 1; asks <= 6; asks++) {
            captured.reset();
            long[] asked = {0};
            StoreBudget budget = StoreBudget.of(Duration.ofNanos(asks), () -> asked[0]++);

            assertFalse(new HandoffUpload(upload(), budget).run(upload().get(StoreSettings.BUNDLE), new OutcomeWriter(stdout)));

            assertEquals("{\"event\":\"store_failed\",\"cause\":\"no_time\"}", output().strip(), "after " + asks);
        }
        assertEquals(0, store.requests);
    }

    /** A large bundle takes its time to encrypt, so the time is asked there and not only before the request. */
    @Test
    void theEncryptionStopsAtTheEndOfTheTime() throws Exception {
        Path bundle = Files.writeString(dir.resolve("TEST-copy"), "TEST content");
        long[] asked = {0};
        StoreBudget over = StoreBudget.of(Duration.ofNanos(1), () -> asked[0]++);

        assertThrows(StoreUnavailableException.class, () -> new HandoffUpload(upload(), over)
                .sealed(StoreSettings.toWrite(upload()).cipher(), bundle, dir.resolve("TEST-object")));
    }

    @Test
    void aWrongSettingIsNamedButNotQuoted() throws Exception {
        for (String name : List.of(StoreSettings.PUT_URL, StoreSettings.KEY, StoreSettings.RUN, StoreSettings.BUNDLE)) {
            Map<String, String> env = upload();
            env.remove(name);
            assertStoreFailed(env, HandoffUpload.MISCONFIGURED);
        }
        Map<String, String> notALink = upload();
        notALink.put(StoreSettings.PUT_URL, "ftp://store.invalid/TEST");
        assertStoreFailed(notALink, HandoffUpload.MISCONFIGURED);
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
}
