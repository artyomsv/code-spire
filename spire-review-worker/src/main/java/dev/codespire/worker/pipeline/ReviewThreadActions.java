package dev.codespire.worker.pipeline;

import dev.codespire.contract.event.IntegrationEvent.CommentsPosted;
import dev.codespire.contract.event.IntegrationEvent.ReviewGenerated;
import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.port.CommentSink;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.scm.CommentRef;
import dev.codespire.contract.scm.ThreadRef;
import org.jboss.logging.Logger;

import java.util.ArrayList;
import java.util.List;

record ReviewThreadActions(CommentIdempotencyStore idempotency) {
    private static final Logger LOG = Logger.getLogger(ReviewWorker.class);

    List<CommentsPosted.ThreadOutcome> actOnVerdicts(CommentSink sink, PostComments command) {
        if (command.runToken() != null && !command.verdicts().isEmpty()) {
            new LegacyReviewClaims(idempotency, command).threads();
        }
        List<CommentsPosted.ThreadOutcome> outcomes = new ArrayList<>();
        for (FindingVerdict verdict : command.verdicts()) {
            // UNCHANGED means the follow-up never touched this finding — no reply, no resolve,
            // no thread interaction at all. The dashboard badge comes from reconciliation_json
            // (written from ALL verdicts at ReviewGenerated), not from ThreadOutcome.
            if (verdict.status() == FindingVerdict.Status.UNCHANGED) {
                continue;
            }
            if (verdict.threadRef() != null) {
                outcomes.add(actOnVerdict(sink, command, verdict));
            }
        }
        return outcomes;
    }

    /**
     * One verdict's thread action: a closing verdict (anything but STILL_OPEN) first tries to
     * resolve the thread — a human who beat us to it (ALREADY_RESOLVED) means we stay quiet and
     * skip the reply entirely; otherwise (resolved-by-us or unsupported) a reply always follows.
     * STILL_OPEN never resolves and always replies. UNCHANGED never reaches this method — the
     * caller (actOnVerdicts) skips it before dispatch, so "closing" here is only ever computed
     * over {@code RESOLVED, ACKNOWLEDGED, SUPERSEDED, STILL_OPEN}.
     */
    private CommentsPosted.ThreadOutcome actOnVerdict(CommentSink sink, PostComments command,
                                                      FindingVerdict verdict) {
        ThreadRef thread = new ThreadRef(verdict.threadRef());
        boolean closing = verdict.status() != FindingVerdict.Status.STILL_OPEN;
        boolean resolvedByBot = false;
        boolean humanResolved = false;
        if (closing) {
            String resolveKey = "resolve:" + runPrefix(command) + verdict.threadRef();
            switch (idempotency.claim(command.reviewId(), ClaimSpace.of(command), resolveKey)) {
                case CommentIdempotencyStore.Claim.AlreadyPosted a -> {
                    resolvedByBot = "bot".equals(a.postedRef());
                    humanResolved = "human".equals(a.postedRef());
                }
                case CommentIdempotencyStore.Claim.Post ignored -> {
                    CommentSink.ThreadResolution resolution = resolveQuietly(sink, command, thread);
                    resolvedByBot = resolution == CommentSink.ThreadResolution.RESOLVED_NOW;
                    humanResolved = resolution == CommentSink.ThreadResolution.ALREADY_RESOLVED;
                    idempotency.markPosted(command.reviewId(), ClaimSpace.of(command), resolveKey,
                            humanResolved ? "human" : resolvedByBot ? "bot" : "unsupported");
                }
            }
            if (humanResolved) {
                // A human closed it first — nothing to add (skip the reply on closing verdicts).
                return new CommentsPosted.ThreadOutcome(verdict.threadRef(), verdict.status(), null, true);
            }
        }
        String replyId = postReply(sink, command, thread, verdict);
        return new CommentsPosted.ThreadOutcome(verdict.threadRef(), verdict.status(), replyId, resolvedByBot);
    }

    private CommentSink.ThreadResolution resolveQuietly(CommentSink sink, PostComments command, ThreadRef thread) {
        try {
            return sink.resolveThread(command.repo(), command.prId(), thread);
        } catch (RuntimeException e) {
            LOG.warnf(WorkerFailures.unwrap(e), "resolve %s failed — continuing reply-only", thread.value());
            return CommentSink.ThreadResolution.UNSUPPORTED;
        }
    }

    private static String runPrefix(PostComments command) {
        return command.runToken() == null ? "" : command.runToken() + ":";
    }

    private String postReply(CommentSink sink, PostComments command, ThreadRef thread, FindingVerdict verdict) {
        String replyKey = "reply:" + runPrefix(command) + thread.value();
        switch (idempotency.claim(command.reviewId(), ClaimSpace.of(command), replyKey)) {
            case CommentIdempotencyStore.Claim.AlreadyPosted already -> {
                return already.postedRef();
            }
            case CommentIdempotencyStore.Claim.Post ignored -> {
                try {
                    CommentRef reply = sink.replyInThread(command.repo(), command.prId(), thread,
                            renderVerdictReply(verdict, command.commit()));
                    idempotency.markPosted(command.reviewId(), ClaimSpace.of(command), replyKey, reply.commentId());
                    return reply.commentId();
                } catch (RuntimeException e) {
                    LOG.warnf(WorkerFailures.unwrap(e), "reply in %s failed", thread.value());
                    return null;   // claim stays NULL -> reclaimable on redelivery
                }
            }
        }
    }

    private String renderVerdictReply(FindingVerdict verdict, String commit) {
        String sha = commit.length() > 7 ? commit.substring(0, 7) : commit;
        String note = verdict.note() == null || verdict.note().isBlank() ? "" : " " + verdict.note();
        return MarkdownHtmlEscape.outsideCode(switch (verdict.status()) {
            case RESOLVED -> "**Fixed in `" + sha + "`.**" + note;
            case STILL_OPEN -> "**Still open after `" + sha + "`:**" + note;
            case ACKNOWLEDGED -> "**Acknowledged** — closing this thread." + note;
            case SUPERSEDED -> "**The flagged code changed in `" + sha + "`** — this finding no longer applies." + note;
            case UNCHANGED -> throw new IllegalStateException("UNCHANGED verdicts never reply");
        });
    }

}
