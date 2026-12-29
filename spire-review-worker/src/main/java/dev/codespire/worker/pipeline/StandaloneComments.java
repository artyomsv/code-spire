package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.event.IntegrationEvent.CommentsPosted;
import dev.codespire.contract.port.CommentSink;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.scm.PostedReview;
import dev.codespire.contract.scm.ScmApiException;
import dev.codespire.worker.pipeline.ReviewPart.Group;
import org.jboss.logging.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.Optional;

/** Reconcile each standalone write before deciding whether the body must carry it. */
final class StandaloneComments {
    private static final Logger LOG = Logger.getLogger(NativeReviewPost.class);
    private final NativeReviewPost.Ports ports;
    private final PostComments command;
    private final ReviewPart part;
    private final ReviewPart.Receipt receipt;
    private final CommentSink.ReviewLimits limits;

    StandaloneComments(NativeReviewPost.Ports ports, PostComments command, ReviewPart part) {
        this.ports = ports;
        this.command = command;
        this.part = part;
        this.receipt = part.receipt;
        this.limits = ports.sink().reviewLimits().orElse(null);
    }

    List<CommentsPosted.PostedInline> settleInline(PostedReview review, Set<String> rest, List<Finding> failed) {
        List<CommentsPosted.PostedInline> inline = new ArrayList<>();
        SingleComments single = new SingleComments(command.reviewId(), ports.rendering().poster(), System::nanoTime);
        boolean follows = !rest.isEmpty() && new ReviewForm(ports.idempotency(), command).is(ReviewForm.Form.WITH_FIRST_COMMENTS);
        for (Group group : receipt.groups) {
            String key = group.anchor().anchorKey();
            if (!receipt.bodyOnly && !rest.isEmpty() && !receipt.threads.containsKey(key)) {
                if (follows && rest.contains(key)) {
                    String posted = single.post(group.anchor(), ReviewPlan.inline(group, ports.rendering()));
                    if (posted != null) {
                        receipt.threads.put(key, posted);
                        part.save();
                    }
                }
            } else if (!receipt.threads.containsKey(key)) {
                if (!receipt.bodyOnly) throw new CommentSink.LookupIncomplete();
                receipt.threads.put(key, fallback(group, review.reviewRef()));
                receipt.uncertainAnchor = null;
                part.save();
            }
            String thread = receipt.threads.get(key);
            if (thread == null) {
                failed.addAll(group.findings());
                continue;
            }
            if (part.number() == 1 && (command.runToken() == null || command.runToken().isBlank())) {
                ports.idempotency().markPosted(command.reviewId(), command.commit(), key, thread);
            }
            Finding first = group.findings().getFirst();
            inline.add(new CommentsPosted.PostedInline(thread, first.path(), first.range().startLine()));
        }
        return inline;
    }

    /** Only a definitive rejection moves this anchor to the updated body. Unknown outcomes need a GET. */
    private String fallback(Group group, String reviewRef) {
        if (ports.part().receipt.fallbackToBodyPart == part.number()) return null;
        String marker = "<!-- code-spire-inline:" + reviewRef + " -->";
        String text = marker + "\n" + ReviewPlan.inline(group, ports.rendering());
        if (limits != null && ReviewPlan.bytes(text) > limits.bodyBytes()) return null;
        if (receipt.uncertainAnchor != null) {
            Optional<String> found = ports.sink().findInline(command.repo(), command.prId(), command.commit(), group.anchor(), marker);
            if (found.isPresent()) return found.orElseThrow();
            if (limits != null) throw new CommentSink.LookupIncomplete();
        }
        receipt.writeRevision = command.dispatchRevision();
        receipt.uncertainAnchor = group.anchor().anchorKey();
        part.save();
        try {
            return ports.rendering().poster().post(group.anchor(), text).thread().value();
        } catch (RuntimeException e) {
            if (WorkerFailures.unwrap(e) instanceof ScmApiException api && api.status() == 422) return null;
            LOG.warnf(UncertainPost.diagnostic(e), "Inline post failed for %s: %s", command.reviewId(), UncertainPost.reason(e));
            throw e;
        }
    }

}
