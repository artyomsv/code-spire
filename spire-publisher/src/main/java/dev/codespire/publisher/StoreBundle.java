package dev.codespire.publisher;

import dev.codespire.workspace.BundleProof;
import dev.codespire.workspace.PublishRepo;

import java.io.IOException;
import java.time.Duration;

/**
 * Names the one bundle of a held build that may go to the build store, for whoever uploads it. The gate does this, because
 * only it has a clone from the forge to prove it with. It never fails a build: without a proof the build stays on its disk.
 */
final class StoreBundle implements AutoCloseable {

    /** No bundle rebuilds the finished build alone, or it could not be found out. */
    static final String NOT_PROVED = "bundle_not_proved";

    /** Short beside the time that the run worker waits for a gate, which also reads every bundle in it. */
    private static final Duration LIMIT = Duration.ofMinutes(1);

    private final PublisherConfig config;

    private final boolean isWanted;

    /** Null when it could not be started. */
    private final BundleProof proof;

    private StoreBundle(PublisherConfig config, boolean isWanted, BundleProof proof) {
        this.config = config;
        this.isWanted = isWanted;
        this.proof = proof;
    }

    /** @param clone fresh from the forge: no bundle was read into it yet */
    static StoreBundle of(PublisherConfig config, PublicationPolicy policy, PublishRepo clone) {
        if (!policy.forStore()) {
            return new StoreBundle(config, false, null);
        }
        try {
            return new StoreBundle(config, true, BundleProof.beforeAnyBundle(clone, config.baseCommit()));
        } catch (IOException | RuntimeException noProof) {
            return new StoreBundle(config, true, null);
        }
    }

    /** Says which bundle holds the head, or why none may go to the store. Nothing is said about a build for the disk. */
    void report(String head, OutcomeWriter outcome) {
        report(head, StoreBudget.of(LIMIT, System::nanoTime), outcome);
    }

    void report(String head, StoreBudget budget, OutcomeWriter outcome) {
        if (!isWanted || head == null) {
            return;
        }
        if (proof == null) {
            outcome.storeFailed(NOT_PROVED);
            return;
        }
        try {
            proof.digestOfOneThatRebuilds(new BundleProof.Question(config.handoffDir(), head, config.bundleMaxBytes(),
                    budget::left)).ifPresentOrElse(digest -> outcome.storeBundle(head, digest),
                    () -> outcome.storeFailed(NOT_PROVED));
        } catch (StoreUnavailableException late) {
            outcome.storeFailed(late.why());
        } catch (IOException | RuntimeException unproved) {
            outcome.storeFailed(NOT_PROVED);
        }
    }

    @Override
    public void close() {
        if (proof != null) {
            proof.close();
        }
    }
}
