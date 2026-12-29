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
import dev.codespire.diff.Anchors;
import dev.codespire.worker.pipeline.ReviewForm.Form;
import org.jboss.logging.Logger;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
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

    /** The stores and the forge this path goes through, and how it settles a review the forge did not confirm. */
    record Ports(CommentIdempotencyStore idempotency, CommentSink sink, Rendering rendering, UncertainPost uncertain) {
    }

    record Outcome(String reviewRef, ReviewVerdict postedVerdict, List<CommentsPosted.PostedInline> inline, String reviewUrl) {
    }

    /** The review the forge holds for this run, and whether its findings still have to go one by one (D7). */
    record Posted(PostedReview review, boolean inlineFallback) {
    }

    record Anchored(InlineAnchor anchor, List<Finding> findings) {
    }

    /** Everything resolved and claimed before the first call to the forge. */
    private record Plan(Map<String, Anchored> anchored, Map<String, String> alreadyPosted,
                        List<Finding> unanchored, List<Finding> failed, Set<String> rest, ReviewForm.Comments comments) {
        boolean isRestMissing() {
            return rest.stream().anyMatch(key -> failed.containsAll(anchored.get(key).findings()));
        }
    }

    private final CommentIdempotencyStore idempotency;
    private final CommentSink sink;
    private final Rendering rendering;
    private final Ports ports;
    private final PostComments command;
    private final Diff diff;
    private final SingleComments single;

    NativeReviewPost(Ports ports, PostComments command, Diff diff) {
        this.idempotency = ports.idempotency();
        this.sink = ports.sink();
        this.rendering = ports.rendering();
        this.ports = ports;
        this.command = command;
        this.diff = diff;
        this.single = new SingleComments(command.reviewId(), rendering.poster(), System::nanoTime);
    }

    /** @return empty when the forge has no native review: the caller runs the legacy path. */
    Optional<Outcome> run() {
        Plan plan = plan();
        Posted posted = findOrPost(plan);
        if (posted == null) {
            return Optional.empty();
        }
        List<CommentsPosted.PostedInline> inline = settleInline(plan, posted);
        finish(plan, posted);
        // The verdict is what the forge accepted: read from it, or kept in the mark (M-4, M-2); unknown stays null.
        PostedReview review = posted.review();
        return Optional.of(new Outcome(review.reviewRef(), review.verdict(), inline, review.reviewUrl()));
    }

    private Plan plan() {
        List<Finding> unanchored = new ArrayList<>();
        Map<String, Anchored> anchored = resolveAnchors(unanchored);
        Map<String, String> alreadyPosted = claimAnchors(anchored.keySet());
        List<InlineComment> comments = commentsFor(anchored, alreadyPosted);
        Set<String> rest = CommentLimit.rest(anchored); // these follow the review one by one
        List<InlineComment> first = comments.stream().filter(c -> !rest.contains(c.anchor().anchorKey())).toList();
        return new Plan(anchored, alreadyPosted, unanchored, new ArrayList<>(), rest, new ReviewForm.Comments(comments, first));
    }

    /**
     * The claim does not say whether it was fresh or reclaimed, so look first: an attempt that died between
     * the POST and the mark left a review the forge still holds (spec §5.1 step 3). The mark is written at
     * once, before any read-back or fallback: everything after it is a read, a per-anchor claimed post or an
     * idempotent PUT, so a crash later re-enters here and finds the mark.
     *
     * @return null when the forge has no native review
     */
    private Posted findOrPost(Plan plan) {
        if (idempotency.claim(command.reviewId(), ClaimSpace.of(command), REVIEW_KEY)
                instanceof CommentIdempotencyStore.Claim.AlreadyPosted marked) {
            return earlier(plan).marked(marked.postedRef());
        }
        Posted posted = earlier(plan).find().orElseGet(() -> ladder(plan).post(plan.comments().first(),
                plan.rest().isEmpty() ? Form.WITH_COMMENTS : Form.WITH_FIRST_COMMENTS));
        if (posted != null) {
            idempotency.markPosted(command.reviewId(), ClaimSpace.of(command), REVIEW_KEY, ReviewMark.of(posted.review()));
        }
        return posted;
    }

    private EarlierReview earlier(Plan plan) {
        return new EarlierReview(ports, command, submission(command.verdict(), plan, plan.comments().all()),
                plan.comments().first());
    }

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
            if (!plan.failed().isEmpty() && new ReviewForm(idempotency, command).mayBeNowhere(plan.isRestMissing())) {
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
            if (idempotency.claim(command.reviewId(), ClaimSpace.of(command), key)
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
    }

    /** The verdict in words when the posted verdict is COMMENT and the assessment is not (D3, D6). */
    private String body(Plan plan, ReviewVerdict posting) {
        String rendered = withRunMarker(rendering.summary().render(plan.unanchored(), plan.failed()), command.runToken());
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
        if (runToken == null || runToken.isBlank()) {
            return body;
        }
        int end = body.indexOf('\n');
        String marker = " <!-- code-spire-run:" + runToken + " -->";
        return end < 0 ? body + marker : body.substring(0, end) + marker + body.substring(end);
    }

    static String withVerdictLine(String body, ReviewVerdict assessment) {
        String line = "**Verdict:** " + (assessment == ReviewVerdict.APPROVE ? "approve" : "changes requested") + "\n\n";
        int cut = body.indexOf("\n\n");
        return cut < 0 ? body + "\n\n" + line : body.substring(0, cut + 2) + line + body.substring(cut + 2);
    }

    /** Every anchor's thread: already posted, inside the review, posted one by one on the fallback, or failed. */
    private List<CommentsPosted.PostedInline> settleInline(Plan plan, Posted posted) {
        List<CommentsPosted.PostedInline> inline = new ArrayList<>();
        boolean restFollows = new ReviewForm(idempotency, command).is(Form.WITH_FIRST_COMMENTS);
        plan.anchored().forEach((key, entry) -> {
            String thread = plan.alreadyPosted().get(key);
            if (thread == null) {
                thread = posted.review().inlineThreads().get(key);
            }
            if (thread == null && (posted.inlineFallback() || restFollows && plan.rest().contains(key))) {
                thread = single.post(entry.anchor(), inlineBody(entry));
            }
            if (thread == null) {
                plan.failed().addAll(entry.findings());
                return;
            }
            if (!plan.alreadyPosted().containsKey(key)) {
                idempotency.markPosted(command.reviewId(), ClaimSpace.of(command), key, thread);
            }
            Finding first = entry.findings().getFirst();
            inline.add(new CommentsPosted.PostedInline(thread, first.path(), first.range().startLine()));
        });
        return inline;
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
