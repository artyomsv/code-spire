package dev.codespire.publisher;

import dev.codespire.encryption.KeptWorkCipher;
import dev.codespire.workspace.BundleTooLargeException;
import dev.codespire.workspace.CheckpointBundles;
import dev.codespire.workspace.CheckpointMissingException;
import dev.codespire.workspace.PublishRepo;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Puts a finished build in the build store: the one bundle that has the ready commit, encrypted before it leaves this
 * container. It never throws and never ends the process, because the caller has work of its own that must not be lost.
 */
final class HandoffUpload {

    /** No readable bundle has the ready commit. */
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
     * @return whether the object is in the store
     */
    boolean run(String head, OutcomeWriter outcome) {
        try {
            outcome.stored(uploaded(StoreSettings.toWrite(env), head));
            return true;
        } catch (StoreUnavailableException unavailable) {
            outcome.storeFailed(unavailable.why());
        } catch (CheckpointMissingException missing) {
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
    private long uploaded(StoreSettings settings, String head) throws IOException {
        Path handoff = Path.of(env.getOrDefault(HandoffDirectory.VARIABLE, HandoffDirectory.DEFAULT));
        budget.left();
        Path directory = Files.createTempDirectory("spire-store-");
        try (StoreTransfer transfer = new StoreTransfer()) {
            Path bundle = CheckpointBundles.copyOf(
                    new CheckpointBundles.Wanted(handoff, head, HandoffDirectory.maxBundleBytes(env)), directory);
            budget.left();
            Path sealed = sealed(settings.cipher(), bundle, directory.resolve("object"));
            transfer.put(settings.link(), sealed, budget);
            return Files.size(sealed);
        } finally {
            PublishRepo.releaseAllPackWindows();
            TemporaryFiles.delete(directory);
        }
    }

    private static Path sealed(KeptWorkCipher cipher, Path bundle, Path target) throws IOException {
        try (InputStream content = Files.newInputStream(bundle); OutputStream out = Files.newOutputStream(target)) {
            cipher.seal(content, out);
        }
        Files.delete(bundle);
        return target;
    }
}
