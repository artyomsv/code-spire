package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.event.IntegrationEvent.CommentsPosted;
import dev.codespire.contract.port.CommentSink;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.contract.scm.CommentRef;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.InlineAnchor;
import dev.codespire.contract.scm.PostedReview;
import dev.codespire.contract.scm.ReviewSubmission;
import dev.codespire.contract.scm.ReviewSubmission.InlineComment;
import dev.codespire.contract.scm.ScmApiException;
import dev.codespire.worker.pipeline.ReviewPart.Group;
import org.jboss.logging.Logger;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.Optional;
import java.util.function.Function;

/**
 * The forge-native review path of PostComments (ADR-047, spec §5.1): claim, find, post, mark at once,
 * read back, fall back, update the body, dismiss a hold. Package-private; {@link ReviewWorker} owns it
 * and supplies the rendering and the legacy inline poster it already has. The posting ladder itself is
 * {@link ReviewPostLadder}.
 */
final class NativeReviewPost {

    static final String REVIEW_KEY = "REVIEW";
    static final String REF_PREFIX = "review:";
    /** Between two findings that share one anchor and so one comment (M-1). */
    static final String FINDING_SEPARATOR = "\n\n---\n\n";
    private static final Logger LOG = Logger.getLogger(NativeReviewPost.class);

    /** Posts one inline comment the legacy way: the worker's backoff and throttle. */
    interface InlinePoster {
        CommentRef post(InlineAnchor anchor, String bodyMd);
    }

    /** Renders the summary body for the given unanchored and failed lists. */
    interface BodyRenderer {
        String render(List<Finding> unanchored, List<Finding> failed);
    }

    /** What the worker renders and posts for this path: the summary, one finding's body, the legacy inline post. */
    record Rendering(BodyRenderer summary, Function<Finding, String> inline, InlinePoster poster) {
    }

    /** The stores and the forge this path goes through. */
    record Ports(CommentIdempotencyStore idempotency, CommentSink sink, Rendering rendering, ReviewPart part, UncertainPost uncertain) {
    }

    record Outcome(List<CommentsPosted.PostedInline> inline, List<ReviewPlan.Page> overflow) {
    }

    // Sinks without a multipart policy keep the original one-by-one overflow path.
    private Set<String> rest = Set.of();
    private final ReviewPart primary;
    private final ReviewPart part;
    private final CommentSink.ReviewLimits limits;
    private final ReviewPart.Receipt receipt;
    private final List<Finding> failed = new ArrayList<>();
    private final CommentIdempotencyStore idempotency;
    private final CommentSink sink;
    private final Rendering rendering;
    private final Ports ports;
    private final PostComments command;
    private final Diff diff;

    NativeReviewPost(Ports ports, PostComments command, Diff diff) {
        this.idempotency = ports.idempotency();
        this.sink = ports.sink();
        this.rendering = ports.rendering();
        this.primary = ports.part();
        this.part = primary.current();
        this.limits = sink.reviewLimits().orElse(null);
        this.receipt = part.receipt;
        this.ports = ports;
        this.command = command;
        this.diff = diff;
    }

    /** @return empty when the forge has no native review: the caller runs the legacy path. */
    Optional<Outcome> run() {
        prepare();
        if (limits == null && receipt.groups.size() > CommentLimit.COMMENTS) {
            var anchored = new LinkedHashMap<String, Group>();
            receipt.groups.forEach(group -> anchored.put(group.anchor().anchorKey(), group));
            rest = CommentLimit.rest(anchored);
        }
        PostedReview review = findOrPost();
        if (review == null) return Optional.empty();
        List<CommentsPosted.PostedInline> inline = settleInline(review);
        if (!receipt.finished) {
            if (receipt.bodyOnly) {
                // A body-only receipt from before bounded posting already owns all of its anchors.
                if (limits != null && primary.receipt.pages == null) planPrimary(new ArrayList<>());
                String updated = body(review.verdict());
                if (primary.receipt.pages != null) {
                    var pages = new ReviewPlan(command, rendering, limits)
                            .update(updated, failed, primary.receipt.pages.size());
                    updated = pages.removeFirst().body();
                    receipt.overflow = pages;
                }
                sink.updateReviewBody(command.repo(), command.prId(), review.reviewRef(), updated);
            }
            if (!receipt.bodyOnly && !rest.isEmpty() && !failed.isEmpty()) {
                try {
                    sink.updateReviewBody(command.repo(), command.prId(), review.reviewRef(), body(review.verdict()));
                } catch (RuntimeException failure) {
                    if (missingOverflow()) throw failure;
                    LOG.warnf("Could not update the note for review %s", command.reviewId());
                }
            }
            if (part.number() == 1 && Boolean.FALSE.equals(command.reviewerMayApprove())) dismissQuietly(review.reviewRef());
            receipt.finished = !missingOverflow();
            part.save();
        }
        return Optional.of(new Outcome(inline, receipt.overflow));
    }

    private boolean missingOverflow() {
        return rest.stream().anyMatch(key -> !receipt.threads.containsKey(key))
                && !new ReviewForm(idempotency, command).is(ReviewForm.Form.WITH_COMMENTS);
    }

    private boolean legacy() {
        return part.number() == 1 && (command.runToken() == null || command.runToken().isBlank());
    }

    // A crash between the POST and its checkpoint loses the response, including any limit
    // headers. On a definitive miss, avoid repeating that dispatch at the original size.
    static final class InterruptedWrite extends RuntimeException {}

    boolean reduce() {
        if (receipt.accepted != null) {
            if (!receipt.bodyOnly || receipt.uncertainAnchor == null) return false;
            // The review already exists. Fold outstanding standalone comments into its update.
            primary.receipt.fallbackToBodyPart = part.number();
            return true;
        }
        return new ReviewPlan(command, rendering, limits).shrink(primary.receipt, receipt.bodyOnly);
    }

    private void prepare() {
        // The primary queue is authoritative after a refusal, even if the continuation's
        // own receipt still contains the membership from the previous dispatch.
        if (receipt.groups != null && receipt.accepted == null && primary.receipt.pages != null) {
            receipt.groups = page().groups();
        }
        if (receipt.groups != null) return;
        receipt.unanchored = new ArrayList<>();
        if (part.number() == 1) {
            receipt.groups = ReviewPlan.resolve(command, diff, receipt.unanchored);
            if (limits != null) planPrimary(receipt.groups);
        }
        if (primary.receipt.pages != null) receipt.groups = page().groups();
        receipt.posting = part.number() == 1 ? command.verdict() : ReviewVerdict.COMMENT;
        // Untagged commands can reuse the old resettable slots. Tagged runs identify old reviews
        // by the exact remote run header, since a local REVIEW mark alone cannot identify the run.
        if (legacy()) {
            receipt.bodyOnly = new ReviewForm(idempotency, command).is(ReviewForm.Form.BODY_ONLY);
            if (idempotency.claim(command.reviewId(), command.commit(), REVIEW_KEY)
                    instanceof CommentIdempotencyStore.Claim.AlreadyPosted old) {
                receipt.accepted = ReviewMark.parse(old.postedRef());
            }
            for (Group group : receipt.groups) {
                String key = group.anchor().anchorKey();
                if (idempotency.claim(command.reviewId(), command.commit(), key)
                        instanceof CommentIdempotencyStore.Claim.AlreadyPosted old) {
                    receipt.threads.put(key, old.postedRef());
                }
            }
        }
        part.save();
    }

    private void planPrimary(List<Group> groups) {
        receipt.pages = new ReviewPlan(command, rendering, limits).plan(groups, receipt.unanchored);
        receipt.unanchored = List.of();
    }

    private List<InlineComment> comments() {
        return receipt.groups.stream()
                .map(group -> new InlineComment(group.anchor(), ReviewPlan.inline(group, rendering))).toList();
    }

    private PostedReview findOrPost() {
        List<InlineComment> comments = comments();
        ReviewForm form = new ReviewForm(idempotency, command);
        if (!rest.isEmpty() && form.is(ReviewForm.Form.WITH_FIRST_COMMENTS)) {
            comments = comments.stream().filter(c -> !rest.contains(c.anchor().anchorKey())).toList();
        }
        PostedReview accepted = receipt.accepted;
        if (accepted != null && (receipt.bodyOnly || !rest.isEmpty() || complete(accepted)) && (!legacy() || receipt.finished)) {
            return accepted;
        }
        ReviewSubmission intended = submission(receipt.posting, receipt.bodyOnly ? List.of() : comments);
        Optional<PostedReview> found = new EarlierReview(ports, command, intended).find(accepted);
        if (found.isPresent()) {
            PostedReview remote = found.orElseThrow();
            if (accepted != null && !accepted.reviewRef().equals(remote.reviewRef())) {
                throw new CommentSink.LookupIncomplete();
            }
            // A later read can omit the URL or show a subsequently dismissed verdict.
            if (accepted == null) {
                accepted = remote;
            } else {
                accepted = new PostedReview(accepted.reviewRef(),
                        accepted.verdict() == null ? remote.verdict() : accepted.verdict(), remote.inlineThreads(),
                        accepted.reviewUrl() == null ? remote.reviewUrl() : accepted.reviewUrl());
            }
        } else if (accepted == null) {
            // A worker upgrade may find an unsettled single-review V7 checkpoint. Keep the original
            // lookup above intact. Only a definitive miss allows us to repartition the frozen groups.
            if (limits != null && primary.receipt.pages == null) {
                planPrimary(receipt.groups);
                receipt.groups = page().groups();
                part.save();
                comments = comments();
            }
            if (limits != null) {
                if (Integer.valueOf(command.dispatchRevision()).equals(receipt.writeRevision)) {
                    throw new InterruptedWrite();
                }
                receipt.writeRevision = command.dispatchRevision();
                part.save();
            }
            if (!rest.isEmpty() && !receipt.bodyOnly) {
                comments = comments.stream().filter(c -> !rest.contains(c.anchor().anchorKey())).toList();
                form.posting(ReviewForm.Form.WITH_FIRST_COMMENTS);
            }
            accepted = new ReviewPostLadder(ports, command, this::submission, part).post(comments);
            if (accepted == null) return null;
        }
        receipt.accepted = accepted;
        receipt.threads.putAll(accepted.inlineThreads());
        part.save();
        if (legacy()) {
            idempotency.markPosted(command.reviewId(), command.commit(), REVIEW_KEY, ReviewMark.of(accepted));
        }
        if (!receipt.bodyOnly && rest.isEmpty() && !complete(accepted)) throw new CommentSink.LookupIncomplete();
        return accepted;
    }

    private boolean complete(PostedReview review) {
        return receipt.groups.stream().allMatch(group -> {
            String key = group.anchor().anchorKey();
            String thread = receipt.threads.getOrDefault(key, review.inlineThreads().get(key));
            return thread != null && !thread.isBlank();
        });
    }

    private ReviewPlan.Page page() {
        return primary.receipt.pages.get(part.number() - 1);
    }

    private ReviewSubmission submission(ReviewVerdict posting, List<InlineComment> comments) {
        return new ReviewSubmission(posting, body(posting), comments);
    }

    /** The verdict in words when the posted verdict is COMMENT and the assessment is not (D3, D6). */
    private String body(ReviewVerdict posting) {
        if (part.number() > 1) return page().body();
        String rendered = receipt.pages == null
                ? withRunMarker(rendering.summary().render(receipt.unanchored, failed), command.runToken())
                : page().body();
        return posting == ReviewVerdict.COMMENT && command.assessment() != ReviewVerdict.COMMENT
                ? withVerdictLine(rendered, command.assessment()) : rendered;
    }

    /**
     * The run's token on the header line, as an HTML comment the forge does not render. The look-first
     * ({@code findReview}) matches on that first line, so a redelivery of this run finds its own
     * half-posted review and a re-run on the same head — which clears the worker's claims — does not
     * reuse the earlier run's review (spire-test PR 55, 2026-10-16). No token: no marker (D10).
     */
    static String withRunMarker(String body, String runToken) {
        return withRunMarker(body, runToken, 1);
    }

    static String withRunMarker(String body, String runToken, int part) {
        if (runToken == null || runToken.isBlank()) {
            return body;
        }
        int end = body.indexOf('\n');
        String marker = " <!-- code-spire-run:" + runToken + " --> <!-- code-spire-part:" + part + " -->";
        return end < 0 ? body + marker : body.substring(0, end) + marker + body.substring(end);
    }

    static String withVerdictLine(String body, ReviewVerdict assessment) {
        String line = "**Verdict:** " + (assessment == ReviewVerdict.APPROVE ? "approve" : "changes requested") + "\n\n";
        int cut = body.indexOf("\n\n");
        return cut < 0 ? body + "\n\n" + line : body.substring(0, cut + 2) + line + body.substring(cut + 2);
    }

    private List<CommentsPosted.PostedInline> settleInline(PostedReview review) {
        List<CommentsPosted.PostedInline> inline = new ArrayList<>();
        SingleComments single = new SingleComments(command.reviewId(), rendering.poster(), System::nanoTime);
        boolean follows = !rest.isEmpty() && new ReviewForm(idempotency, command).is(ReviewForm.Form.WITH_FIRST_COMMENTS);
        for (Group group : receipt.groups) {
            String key = group.anchor().anchorKey();
            if (!receipt.bodyOnly && !rest.isEmpty() && !receipt.threads.containsKey(key)) {
                if (follows && rest.contains(key)) {
                    String posted = single.post(group.anchor(), ReviewPlan.inline(group, rendering));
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
            if (legacy()) idempotency.markPosted(command.reviewId(), command.commit(), key, thread);
            Finding first = group.findings().getFirst();
            inline.add(new CommentsPosted.PostedInline(thread, first.path(), first.range().startLine()));
        }
        return inline;
    }

    /** Only a definitive rejection moves this anchor to the updated body. Unknown outcomes need a GET. */
    private String fallback(Group group, String reviewRef) {
        if (primary.receipt.fallbackToBodyPart == part.number()) return null;
        String marker = "<!-- code-spire-inline:" + reviewRef + " -->";
        String text = marker + "\n" + ReviewPlan.inline(group, rendering);
        if (limits != null && ReviewPlan.bytes(text) > limits.bodyBytes()) return null;
        if (receipt.uncertainAnchor != null) {
            Optional<String> found = sink.findInline(command.repo(), command.prId(), command.commit(), group.anchor(), marker);
            if (found.isPresent()) return found.orElseThrow();
            if (limits != null && Integer.valueOf(command.dispatchRevision()).equals(receipt.writeRevision)) {
                throw new InterruptedWrite();
            }
        }
        receipt.writeRevision = command.dispatchRevision();
        receipt.uncertainAnchor = group.anchor().anchorKey();
        part.save();
        try {
            return rendering.poster().post(group.anchor(), text).thread().value();
        } catch (RuntimeException e) {
            if (WorkerFailures.unwrap(e) instanceof ScmApiException api && api.status() == 422) return null;
            LOG.warnf("Inline post failed for %s: %s", command.reviewId(), UncertainPost.reason(e));
            throw e;
        }
    }

    /** D11. A failure here must not fail the run: the Comment review is posted, and the next run tries again. */
    private void dismissQuietly(String reviewRef) {
        try {
            sink.dismissOwnChangesRequested(command.repo(), command.prId(),
                            "Superseded by review " + reviewRef + ": the reviewer may not change merge state on this repository")
                    .ifPresent(dismissed -> LOG.infof("review %s: dismissed the standing changes-requested review %s",
                            command.reviewId(), dismissed));
        } catch (RuntimeException e) {
            LOG.warnf("review %s: could not dismiss the standing changes-requested review after posting %s: %s",
                    command.reviewId(), reviewRef, UncertainPost.reason(e));
        }
    }
}
