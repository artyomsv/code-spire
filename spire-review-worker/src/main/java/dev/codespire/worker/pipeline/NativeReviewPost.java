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
import java.util.List;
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

<<<<<<< HEAD
    /** The stores and the forge this path goes through. */
    record Ports(CommentIdempotencyStore idempotency, CommentSink sink, Rendering rendering, ReviewPart part) {
=======
    /** The stores and the forge this path goes through, and how it settles a review the forge did not confirm. */
    record Ports(CommentIdempotencyStore idempotency, CommentSink sink, Rendering rendering, UncertainPost uncertain) {
>>>>>>> spire-base-ac4df5e2122da32be2985b1e39fd06419f2cf4aa
    }

    record Outcome(List<CommentsPosted.PostedInline> inline, List<ReviewPlan.Page> overflow) {
    }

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
<<<<<<< HEAD
        this.primary = ports.part();
        this.part = primary.current();
        this.limits = sink.reviewLimits().orElse(null);
        this.receipt = part.receipt;
=======
        this.ports = ports;
>>>>>>> spire-base-ac4df5e2122da32be2985b1e39fd06419f2cf4aa
        this.command = command;
        this.diff = diff;
    }

    /** @return empty when the forge has no native review: the caller runs the legacy path. */
    Optional<Outcome> run() {
        prepare();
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
            if (part.number() == 1 && Boolean.FALSE.equals(command.reviewerMayApprove())) dismissQuietly(review.reviewRef());
            receipt.finished = true;
            part.save();
        }
        return Optional.of(new Outcome(inline, receipt.overflow));
    }

    private boolean legacy() {
        return part.number() == 1 && (command.runToken() == null || command.runToken().isBlank());
    }

<<<<<<< HEAD
    // A crash between the POST and its checkpoint loses the response, including any limit
    // headers. On a definitive miss, avoid repeating that dispatch at the original size.
    static final class InterruptedWrite extends RuntimeException {}

    boolean reduce() {
        if (receipt.accepted != null) {
            if (!receipt.bodyOnly || receipt.uncertainAnchor == null) return false;
            // The review already exists. Fold outstanding standalone comments into its update.
            primary.receipt.fallbackToBodyPart = part.number();
            return true;
=======
    /**
     * The claim does not say whether it was fresh or reclaimed, so look first: an attempt that died between
     * the POST and the mark left a review the forge still holds (spec §5.1 step 3). The mark is written at
     * once, before any read-back or fallback: everything after it is a read, a per-anchor claimed post or an
     * idempotent PUT, so a crash later re-enters here and finds the mark.
     *
     * @return null when the forge has no native review
     */
    private Posted findOrPost(Plan plan) {
        if (idempotency.claim(command.reviewId(), command.commit(), REVIEW_KEY)
                instanceof CommentIdempotencyStore.Claim.AlreadyPosted marked) {
            return earlier(plan).marked(marked.postedRef());
>>>>>>> spire-base-ac4df5e2122da32be2985b1e39fd06419f2cf4aa
        }
<<<<<<< HEAD
        return new ReviewPlan(command, rendering, limits).shrink(primary.receipt, receipt.bodyOnly);
=======
        Posted posted = earlier(plan).find().orElseGet(() -> ladder(plan).post(plan.comments()));
        if (posted != null) {
            idempotency.markPosted(command.reviewId(), command.commit(), REVIEW_KEY, ReviewMark.of(posted.review()));
        }
        return posted;
>>>>>>> spire-base-ac4df5e2122da32be2985b1e39fd06419f2cf4aa
    }

<<<<<<< HEAD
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
        PostedReview accepted = receipt.accepted;
        if (accepted != null && (receipt.bodyOnly || complete(accepted)) && (!legacy() || receipt.finished)) {
            return accepted;
        }
        ReviewSubmission intended = submission(receipt.posting, receipt.bodyOnly ? List.of() : comments);
        Optional<PostedReview> found = sink.findReview(command.repo(), command.prId(), command.commit(), intended);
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
            accepted = new ReviewPostLadder(sink, command, this::submission, part).post(comments);
            if (accepted == null) return null;
        }
        receipt.accepted = accepted;
        receipt.threads.putAll(accepted.inlineThreads());
        part.save();
        if (legacy()) {
            idempotency.markPosted(command.reviewId(), command.commit(), REVIEW_KEY, ReviewMark.of(accepted));
        }
        if (!receipt.bodyOnly && !complete(accepted)) throw new CommentSink.LookupIncomplete();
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
=======
    private EarlierReview earlier(Plan plan) {
        return new EarlierReview(ports, command, submission(command.verdict(), plan, plan.comments()));
>>>>>>> spire-base-ac4df5e2122da32be2985b1e39fd06419f2cf4aa
    }

<<<<<<< HEAD
    private ReviewSubmission submission(ReviewVerdict posting, List<InlineComment> comments) {
        return new ReviewSubmission(posting, body(posting), comments);
=======
    private ReviewPostLadder ladder(Plan plan) {
        return new ReviewPostLadder(ports, command, (posting, comments) -> submission(posting, plan, comments));
    }

    /** The body update the ladder owes (D7) or a failed inline post needs, then the hold release (D11). */
    private void finish(Plan plan, Posted posted) {
        String reviewRef = posted.review().reviewRef();
        if (posted.inlineFallback() || !plan.failed().isEmpty()) {
            // The verdict line belongs to the verdict that stands; an older mark without one gets the command's.
            ReviewVerdict standing = posted.review().verdict();
            updateBody(plan, posted, body(plan, standing == null ? command.verdict() : standing));
        }
        if (Boolean.FALSE.equals(command.reviewerMayApprove())) {
            dismissQuietly(reviewRef);
        }
    }

    /**
     * The review and its verdict are on the forge, so a failed update does not fail the round (artyomsv/code-spire#727).
     * One case does: findings without a thread, when it is not known that the review was sent with its comments. They may be
     * nowhere on the forge, and a next try posts them.
     */
    private void updateBody(Plan plan, Posted posted, String bodyMd) {
        String reviewRef = posted.review().reviewRef();
        try {
            sink.updateReviewBody(command.repo(), command.prId(), reviewRef, bodyMd);
        } catch (RuntimeException e) {
            if (!plan.failed().isEmpty()
                    && !new ReviewForm(idempotency, command).is(ReviewForm.Form.WITH_COMMENTS)) {
                throw UncertainPost.quoteless("The body of the review " + reviewRef + " could not be updated", e);
            }
            LOG.warnf("review %s: the body of the review %s could not be updated: %s", command.reviewId(), reviewRef,
                    UncertainPost.reason(e));
        }
    }

    private Map<String, Anchored> resolveAnchors(List<Finding> unanchored) {
        Map<String, Anchored> anchored = new LinkedHashMap<>();
        for (Finding finding : command.findings().findings()) {
            Optional<InlineAnchor> resolved = Anchors.resolveLine(
                    diff.files(), finding.path(), finding.range().startLine(), finding.range().endLine());
            if (resolved.isEmpty()) {
                unanchored.add(finding);
                continue;
            }
            InlineAnchor anchor = resolved.orElseThrow();
            anchored.computeIfAbsent(anchor.anchorKey(), key -> new Anchored(anchor, new ArrayList<>())).findings().add(finding);
        }
        return anchored;
    }

    /** Claims every anchor key before any call; answers the keys a previous attempt already posted. */
    private Map<String, String> claimAnchors(Iterable<String> keys) {
        Map<String, String> alreadyPosted = new LinkedHashMap<>();
        for (String key : keys) {
            if (idempotency.claim(command.reviewId(), command.commit(), key)
                    instanceof CommentIdempotencyStore.Claim.AlreadyPosted already) {
                alreadyPosted.put(key, already.postedRef());
            }
        }
        return alreadyPosted;
    }

    /**
     * One comment per anchor. The claim, the read-back and the thread record are all keyed by the anchor,
     * so a second comment at the same anchor would be posted and then owned by nobody (M-1); the findings
     * that share an anchor share its comment.
     */
    private List<InlineComment> commentsFor(Map<String, Anchored> anchored, Map<String, String> alreadyPosted) {
        List<InlineComment> comments = new ArrayList<>();
        anchored.forEach((key, entry) -> {
            if (!alreadyPosted.containsKey(key)) {
                comments.add(new InlineComment(entry.anchor(), inlineBody(entry)));
            }
        });
        return comments;
    }

    /**
     * The comment for one anchor, escaped once and whole: escaped one finding at a time, a fence one finding leaves open
     * is closed by the next, and HTML that was code on its own is markup in the shared comment (review of PR 364, M-3).
     */
    private String inlineBody(Anchored entry) {
        return MarkdownHtmlEscape.outsideCode(
                String.join(FINDING_SEPARATOR, entry.findings().stream().map(rendering.inline()).toList()));
    }

    private ReviewSubmission submission(ReviewVerdict posting, Plan plan, List<InlineComment> comments) {
        return new ReviewSubmission(posting, body(plan, posting), comments);
>>>>>>> spire-base-ac4df5e2122da32be2985b1e39fd06419f2cf4aa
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
        for (Group group : receipt.groups) {
            String key = group.anchor().anchorKey();
            if (!receipt.threads.containsKey(key)) {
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
<<<<<<< HEAD
            if (WorkerFailures.unwrap(e) instanceof ScmApiException api && api.status() == 422) return null;
            throw e;
=======
            LOG.warnf("Inline post failed for %s at %s: %s", command.reviewId(), entry.anchor().anchorKey(),
                    UncertainPost.reason(e));
            return null;
>>>>>>> spire-base-ac4df5e2122da32be2985b1e39fd06419f2cf4aa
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
