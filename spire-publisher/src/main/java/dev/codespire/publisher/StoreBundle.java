package dev.codespire.publisher;

import dev.codespire.workspace.BundleProof;
import dev.codespire.workspace.PublishRepo;

import java.io.IOException;
import java.time.Duration;
import java.util.Optional;

/**
 * Names the one bundle of a held build that may go to the build store, for whoever uploads it. The gate does this, because
 * only it has a clone from the forge to prove it with. It never fails a build: without a proof the build stays on its disk.
 */
final class StoreBundle implements AutoCloseable {

    /** No bundle rebuilds the finished build alone, or it could not be found out. */
    static final String NOT_PROVED = "bundle_not_proved";

    /** Short beside the time that the run worker waits for a gate, which also reads every bundle in it. */
    static final Duration LIMIT = Duration.ofMinutes(1);

    private final PublisherConfig config;

    private final boolean isWanted;

    /** Null when it could not be started. */
    private final BundleProof proof;

    private StoreBundle(PublisherConfig config, boolean isWanted, BundleProof proof) {
        this.config = config;
        this.isWanted = isWanted;
        this.proof = proof;
    }

    /** Names nothing: the build does not go to a store. */
    static StoreBundle none(PublisherConfig config) {
        return new StoreBundle(config, false, null);
    }

    /** @param clone fresh from the forge: no bundle was read into it yet */
    static StoreBundle of(PublisherConfig config, PublicationPolicy policy, PublishRepo clone) {
        if (!policy.forStore()) {
            return none(config);
        }
        try {
            return new StoreBundle(config, true, BundleProof.beforeAnyBundle(clone, config.baseCommit()));
        } catch (IOException | RuntimeException noProof) {
            return new StoreBundle(config, true, null);
        }
    }

    /** Whether there is a build to name: one for the store that has work. Nothing is said about any other. */
    boolean isAskedFor(String head) {
        return isWanted && head != null;
    }

    /** Says which bundle holds the head, or why none may go to the store. */
    void report(String head, OutcomeWriter outcome) {
        if (isAskedFor(head)) {
            report(head, StoreBudget.of(LIMIT, System::nanoTime), outcome);
        }
    }

    /**
     * The same within this budget, and only for a caller that knows that it is asked for.
     *
     * @return the SHA-256 of the bundle that it named
     */
    Optional<String> report(String head, StoreBudget budget, OutcomeWriter outcome) {
        Optional<String> digest = Optional.empty();
        String why = NOT_PROVED;
        try {
            if (proof != null) {
                digest = proof.digestOfOneThatRebuilds(new BundleProof.Question(config.handoffDir(), head,
                        config.bundleMaxBytes(), budget::left));
            }
        } catch (StoreUnavailableException late) {
            why = late.why();
        } catch (IOException | RuntimeException unproved) {
            // Said below: a proof that failed is no proof.
        }
        String refusal = why;
        digest.ifPresentOrElse(named -> outcome.storeBundle(head, named), () -> outcome.storeFailed(refusal));
        return digest;
    }

    /** Removes the files of the proof. It may be called again. */
    @Override
    public void close() {
        if (proof != null) {
            proof.close();
        }
    }
}
