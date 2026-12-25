package dev.codespire.publisher;

import dev.codespire.encryption.KeptWorkCipher;
import dev.codespire.workspace.CheckpointMissingException;
import dev.codespire.workspace.ScratchFiles;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;

/**
 * Reads a finished build from the build store, for a container that would else read its bundles from the disk. The one
 * bundle is written where that container looks for bundles, after all of it was checked.
 */
final class StoredHandoff {

    /** The cause of a failure that says nothing about the build: the store can be asked again later. */
    static final String UNAVAILABLE = "STORE_UNAVAILABLE";

    static final String BUNDLE = "1.bundle";

    private StoredHandoff() {
    }

    /** What is read, for the text of the failure, and where it goes. */
    record Wanted(String head, Path directory) {
    }

    /**
     * Does nothing when the environment names no link to read.
     *
     * @throws CheckpointMissingException only when the store answered that there is no such object
     * @throws StoreUnavailableException  for everything else
     */
    static void fetch(Map<String, String> env, Wanted wanted) throws IOException {
        if (!StoreSettings.isReadFromStore(env)) {
            return;
        }
        StoreSettings settings = StoreSettings.toRead(env);
        StoreBudget budget = StoreBudget.startedNow(env);
        long maxBytes = HandoffDirectory.maxBundleBytes(env);
        budget.left(); // Nothing left: the store is not even asked.
        Path directory = temporary();
        try (StoreTransfer transfer = new StoreTransfer(settings.link(), StoreRoute.of(env))) {
            Path sealed = directory.resolve("object");
            boolean isThere = transfer.get(
                    new StoreTransfer.Target(sealed, KeptWorkCipher.sealedLimit(maxBytes)), budget);
            if (!isThere) {
                throw new CheckpointMissingException(wanted.head());
            }
            Path bundle = opened(settings.cipher(), sealed, new Limits(maxBytes, budget));
            place(bundle, wanted.directory());
        } finally {
            ScratchFiles.delete(directory);
        }
    }

    /**
     * {@link #fetch} for a caller that ends with an exit code.
     *
     * @return 0, or the exit code after the failure was written: {@value VerifyPrepareMain#CHECKPOINT_MISSING} only when
     *         the store has no such object
     */
    static int fetchOrReport(Map<String, String> env, Wanted wanted, OutcomeWriter outcome) {
        try {
            fetch(env, wanted);
            return 0;
        } catch (CheckpointMissingException missing) {
            outcome.failed("CHECKPOINT_MISSING", missing.getMessage());
            return VerifyPrepareMain.CHECKPOINT_MISSING;
        } catch (IOException | RuntimeException unavailable) {
            // Every message here is written by this package and names no value; the writer removes the link and the key.
            outcome.failed(UNAVAILABLE, unavailable.getMessage());
            return 1;
        }
    }

    private static Path temporary() throws StoreUnavailableException {
        try {
            return Files.createTempDirectory("spire-store-");
        } catch (IOException disk) {
            throw new StoreUnavailableException(StoreUnavailableException.NOT_WRITTEN);
        }
    }

    /** How large and how long an object may be read. */
    record Limits(long maxBytes, StoreBudget budget) {
    }

    static Path opened(KeptWorkCipher cipher, Path sealed, Limits limits) throws StoreUnavailableException {
        Path bundle = sealed.resolveSibling(BUNDLE);
        try (InputStream in = new TimedStream(Files.newInputStream(sealed), limits.budget()::left);
             OutputStream out = Files.newOutputStream(bundle)) {
            cipher.open(in, out, limits.maxBytes());
        } catch (IOException refused) {
            limits.budget().left(); // The cipher does not pass on why a read failed, and the end of the time is no bad object.
            throw new StoreUnavailableException(StoreUnavailableException.NOT_DECRYPTED);
        }
        return bundle;
    }

    private static void place(Path bundle, Path directory) throws StoreUnavailableException {
        try {
            Files.createDirectories(directory);
            Files.move(bundle, directory.resolve(BUNDLE), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException disk) {
            throw new StoreUnavailableException(StoreUnavailableException.NOT_WRITTEN);
        }
    }
}
