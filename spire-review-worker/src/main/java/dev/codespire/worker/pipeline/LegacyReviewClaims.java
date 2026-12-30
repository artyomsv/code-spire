package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.scm.PostedReview;
import dev.codespire.worker.pipeline.ReviewPart.Group;

import java.util.List;

/** Resettable slots predate run tokens. Import them only after matching the remote
 * run header AND its review id, never on a fresh submission to the same head. */
record LegacyReviewClaims(CommentIdempotencyStore store, PostComments command) {
    void restoreUntagged(ReviewPart.Receipt receipt) {
        receipt.bodyOnly = new ReviewForm(store, command).is(ReviewForm.Form.BODY_ONLY);
        if (store.claim(command.reviewId(), ClaimSpace.of(command), NativeReviewPost.REVIEW_KEY)
                instanceof CommentIdempotencyStore.Claim.AlreadyPosted old) {
            receipt.accepted = ReviewMark.parse(old.postedRef());
        }
        for (Group group : receipt.groups) {
            String key = group.anchor().anchorKey();
            if (store.claim(command.reviewId(), ClaimSpace.of(command), key)
                    instanceof CommentIdempotencyStore.Claim.AlreadyPosted old) {
                receipt.threads.put(key, old.postedRef());
            }
        }
    }

    private String read(String key) {
        return store.payload(command.reviewId(), ClaimSpace.of(command), key);
    }

    boolean present() {
        return command.runToken() != null && read(NativeReviewPost.REVIEW_KEY) != null;
    }

    boolean restore(PostedReview remote, ReviewPart.Receipt receipt) {
        String mark = read(NativeReviewPost.REVIEW_KEY);
        if (mark == null || !remote.reviewRef().equals(ReviewMark.parse(mark).reviewRef())) return false;
        receipt.bodyOnly = new ReviewForm(store, command).is(ReviewForm.Form.BODY_ONLY);
        for (Group group : receipt.groups) {
            String key = group.anchor().anchorKey();
            String thread = read(key);
            if (thread != null) receipt.threads.putIfAbsent(key, thread);
        }
        return true;
    }

    // Older workers acted on threads before the POST. There may be no REVIEW mark yet.
    void threads() {
        if (command.runToken() == null || command.runToken().isBlank()) return;
        for (dev.codespire.contract.review.FindingVerdict verdict : command.verdicts()) {
            if (verdict.threadRef() == null) continue;
            for (String prefix : List.of("resolve:", "reply:")) {
                copy(prefix + verdict.threadRef(), prefix + command.runToken() + ":" + verdict.threadRef());
            }
        }
    }

    void label() {
        if (command.runToken() == null || command.runToken().isBlank()) return;
        copy(VerdictLabels.CLAIM_KEY, VerdictLabels.CLAIM_KEY + ":" + command.runToken());
    }

    private void copy(String oldKey, String newKey) {
        String value = read(oldKey);
        if (value == null || !owns(oldKey)) return;
        if (store.claim(command.reviewId(), ClaimSpace.of(command), newKey)
                instanceof CommentIdempotencyStore.Claim.Post) {
            store.markPosted(command.reviewId(), ClaimSpace.of(command), newKey, value);
        }
    }

    private boolean owns(String key) {
        String owner = "LABEL:legacy-owner:" + key;
        if (store.claim(command.reviewId(), ClaimSpace.of(command), owner)
                instanceof CommentIdempotencyStore.Claim.AlreadyPosted taken) {
            return command.runToken().equals(taken.postedRef());
        }
        store.markPosted(command.reviewId(), ClaimSpace.of(command), owner, command.runToken());
        return true;
    }
}
