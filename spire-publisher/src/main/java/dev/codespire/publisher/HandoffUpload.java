package dev.codespire.publisher;

import dev.codespire.encryption.KeptWorkCipher;
import dev.codespire.workspace.BundleTooLargeException;
import dev.codespire.workspace.CheckpointBundles;
import dev.codespire.workspace.ScratchFiles;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Map;

/**
 * Puts a finished build in the build store: the one bundle that the gate proved, encrypted before it leaves this
 * container. It never throws and never ends the process, because the caller has work of its own that must not be lost.
 */
final class HandoffUpload {

    /** No readable bundle is the one that the gate proved. */
    static final String BUNDLE_MISSING = "bundle_missing";
    static final String BUNDLE_TOO_LARGE = "bundle_too_large";
    static final String MISCONFIGURED = "misconfigured";

    private final Map<String, String> env;

    private final StoreBudget budget;

    HandoffUpload(Map<String, String> env, StoreBudget budget) {
        this.env = env;
        this.budget = budget;
    }

    /**
     * Uploads and says how it ended, on one line.
     *
     * @param sha256 the bundle to send, as {@link StoreBundle} named it
     * @return whether the object is in the store
     */
    boolean run(String sha256, OutcomeWriter outcome) {
        try {
            outcome.stored(uploaded(StoreSettings.toWrite(env), sha256));
            return true;
        } catch (StoreUnavailableException unavailable) {
            outcome.storeFailed(unavailable.why());
        } catch (NoSuchFileException missing) {
            outcome.storeFailed(BUNDLE_MISSING);
        } catch (BundleTooLargeException tooLarge) {
            outcome.storeFailed(BUNDLE_TOO_LARGE);
        } catch (IOException disk) {
            outcome.storeFailed(StoreUnavailableException.NOT_WRITTEN);
        } catch (IllegalStateException | IllegalArgumentException refused) {
            outcome.storeFailed(MISCONFIGURED);
        } catch (RuntimeException unexpected) {
            outcome.storeFailed(StoreUnavailableException.OTHER);
        }
        return false;
    }

    /** The object needs a known length, so it is encrypted to a file first. */
    private long uploaded(StoreSettings settings, String sha256) throws IOException {
        Path handoff = Path.of(env.getOrDefault(HandoffDirectory.VARIABLE, HandoffDirectory.DEFAULT));
        budget.left();
        Path directory = Files.createTempDirectory("spire-store-");
        try (StoreTransfer transfer = new StoreTransfer(settings.link())) {
            Path bundle = CheckpointBundles.copyOf(
                    new CheckpointBundles.Wanted(handoff, sha256, HandoffDirectory.maxBundleBytes(env), budget::left), directory);
            Path sealed = sealed(settings.cipher(), bundle, directory.resolve("object"));
            transfer.put(sealed, budget);
            return Files.size(sealed);
        } finally {
            ScratchFiles.delete(directory);
        }
    }

    private Path sealed(KeptWorkCipher cipher, Path bundle, Path target) throws IOException {
        try (InputStream content = new TimedStream(Files.newInputStream(bundle), budget::left);
             OutputStream out = Files.newOutputStream(target)) {
            cipher.seal(content, out);
        }
        Files.delete(bundle);
        return target;
    }
}
