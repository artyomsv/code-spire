package dev.codespire.publisher;

import dev.codespire.encryption.KeptWorkCipher;
import dev.codespire.workspace.PublishRepo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;

/** A finished build of a real git repository, a stand-in for the store, and the environment that a container gets. */
abstract class StoredHandoffCase {

    static final String RUN = "TEST-run-1";
    static final String OBJECT = "TEST-object";
    static final int ANY_FAILURE = 1;

    @TempDir
    Path dir;

    final ByteArrayOutputStream captured = new ByteArrayOutputStream();
    final PrintStream stdout = new PrintStream(captured, true, StandardCharsets.UTF_8);
    final String key = KeptWorkCipher.newKey();
    StoreServer store;
    GitFixture git;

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

    Map<String, String> upload() {
        try {
            return new HashMap<>(Map.of(StoreSettings.PUT_URL, store.link(OBJECT), StoreSettings.KEY, key,
                    StoreSettings.RUN, RUN, StoreSettings.BUNDLE, digestOf(git.handoff.resolve("1.bundle")),
                    HandoffDirectory.VARIABLE, git.handoff.toString()));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static String digestOf(Path bundle) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(bundle)));
    }

    Map<String, String> download() {
        return new HashMap<>(Map.of(StoreSettings.GET_URL, store.link(OBJECT), StoreSettings.KEY, key,
                StoreSettings.RUN, RUN));
    }

    void assertNoSecretInOutput() {
        assertFalse(output().contains("X-Amz-Signature"), output());
        assertFalse(output().contains(StoreServer.SIGNATURE), output());
        assertFalse(output().contains(key), "the data key is in the output");
    }

    String output() {
        return captured.toString(StandardCharsets.UTF_8);
    }
}
