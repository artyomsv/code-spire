package dev.codespire.worker.pipeline;

import dev.codespire.encryption.EncryptionService;
import org.jboss.logging.Logger;

import java.util.List;

/**
 * The idempotency rows whose value is a review payload, not a forge ref, and their sealing (artyomsv/code-spire#529):
 * findings are encrypted at rest (docs/SECURITY.md), and these rows hold a whole review result, a reconcile outcome,
 * the numbered prior findings, a harness outcome or the declined findings. {@link CommentIdempotencyStore} seals them
 * on write and opens them on read, so no caller handles ciphertext.
 *
 * <p>Other rows stay as they are: forge refs, review marks, label outcomes, agent answers (already sealed by their own
 * lane) and the {@code FAILED|} markers a query matches by prefix. A row written before this class is plain JSON, and
 * opening it returns it unchanged: base64 never starts with a brace or a bracket.
 */
final class SealedPayloads {

    private static final Logger LOG = Logger.getLogger(SealedPayloads.class);
    /** What the first workers stored under {@code LLM} before the result itself was kept; ReviewWorker skips it. */
    static final String LEGACY_MARKER = "generated";

    /** The exact keys of payload rows. */
    static final List<String> KEYS = List.of(ReviewWorker.LLM_KEY, ReconcileCall.RECONCILE_KEY);
    /** The key prefixes of payload rows; their SQL form is {@link #SQL_KEYS}. */
    static final List<String> PREFIXES = List.of(ReviewWorker.LLM_AFTER_PREFIX,
            HarnessReviewWorker.CLAIM_PREFIX + "prepare#", HarnessReviewWorker.CLAIM_PREFIX + "finish#",
            HarnessReviewWorker.CLAIM_PREFIX + "declined#");
    /** The same set in SQL, for the backfill; {@code SealedPayloadsTest} holds it equal to the lists above. */
    static final String SQL_KEYS = "(anchor_key IN ('LLM', 'LLM:reconcile') OR anchor_key LIKE 'LLM@%' "
            + "OR anchor_key LIKE 'harness:prepare#%' OR anchor_key LIKE 'harness:finish#%' "
            + "OR anchor_key LIKE 'harness:declined#%')";

    private final EncryptionService encryption;

    SealedPayloads(EncryptionService encryption) {
        this.encryption = encryption;
    }

    /** Whether the row under {@code anchorKey} holds a review payload. */
    static boolean isPayload(String anchorKey) {
        return anchorKey != null && (KEYS.contains(anchorKey) || PREFIXES.stream().anyMatch(anchorKey::startsWith));
    }

    /** Whether a stored value is plain, as every payload row was before sealing (review of PR artyomsv/code-spire#542). */
    static boolean isPlain(String stored) {
        return stored.startsWith("{") || stored.startsWith("[") || LEGACY_MARKER.equals(stored);
    }

    /** What to store for {@code value} under {@code slot}: sealed when it is a payload, as it is otherwise. */
    String sealed(CommentIdempotencyStore.Slot slot, String value) {
        if (value == null || !isPayload(slot.anchorKey())) {
            return value;
        }
        return encryption.encryptString(value, aad(slot));
    }

    /**
     * The value stored under {@code slot}, opened when it is a sealed payload. A sealed payload that cannot be opened
     * (another keyset, a row moved) throws, with no cause so it is not retried: reading it as missing would pay for the
     * model call again.
     */
    String opened(CommentIdempotencyStore.Slot slot, String stored) {
        if (stored == null || !isPayload(slot.anchorKey()) || isPlain(stored)) {
            return stored;
        }
        try {
            return encryption.decryptString(stored, aad(slot));
        } catch (RuntimeException unreadable) {
            LOG.errorf(unreadable, "The stored payload %s of %s on %s could not be opened", slot.anchorKey(),
                    slot.reviewId(), slot.commit());
            throw new IllegalStateException("The stored payload " + slot.anchorKey() + " of " + slot.reviewId()
                    + " on " + slot.commit() + " could not be opened: check that spire.encryption.keyset is the one "
                    + "that wrote it, or Re-run the review to start the round again");
        }
    }

    /** The row binding, as the agent lane's sealed answers use it. */
    private static String aad(CommentIdempotencyStore.Slot slot) {
        return AgentReviewWorker.aad(slot.reviewId(), slot.commit(), slot.anchorKey());
    }
}
