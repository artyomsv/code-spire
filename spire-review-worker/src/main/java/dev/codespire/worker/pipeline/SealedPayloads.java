package dev.codespire.worker.pipeline;

import dev.codespire.encryption.EncryptionService;
import org.jboss.logging.Logger;

import java.util.regex.Pattern;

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

    /**
     * The whole key of every payload row: {@code LLM}, {@code LLM:reconcile}, {@code LLM@<prior head>} and the harness
     * {@code prepare}, {@code finish} and {@code declined} slots of a round. Whole keys, not prefixes: an inline slot is
     * {@code path:line:side}, and a file named {@code LLM@notes.md} must stay a ref (review of PR
     * artyomsv/code-spire#542). One pattern serves Java and Postgres ({@link #SQL_KEYS}), so the two never drift.
     */
    static final String KEY_REGEX = "^(LLM|LLM:reconcile|LLM@[0-9a-f]{7,64}|harness:(prepare|finish|declined)#[0-9]+)$";
    private static final Pattern KEY = Pattern.compile(KEY_REGEX);
    /** The same set in SQL, for the backfill. */
    static final String SQL_KEYS = "anchor_key ~ '" + KEY_REGEX + "'";

    private final EncryptionService encryption;

    SealedPayloads(EncryptionService encryption) {
        this.encryption = encryption;
    }

    /** Whether the row under {@code anchorKey} holds a review payload. */
    static boolean isPayload(String anchorKey) {
        return anchorKey != null && KEY.matcher(anchorKey).matches();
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

    /** {@link #opened}, or null when a sealed payload cannot be opened (already logged there). */
    String openedOrNull(CommentIdempotencyStore.Slot slot, String stored) {
        try {
            return opened(slot, stored);
        } catch (IllegalStateException unopenable) { // a reader of this payload reads it through payload(), which fails
            return null;
        }
    }

    /** The row binding, as the agent lane's sealed answers use it. */
    private static String aad(CommentIdempotencyStore.Slot slot) {
        return AgentReviewWorker.aad(slot.reviewId(), slot.commit(), slot.anchorKey());
    }
}
