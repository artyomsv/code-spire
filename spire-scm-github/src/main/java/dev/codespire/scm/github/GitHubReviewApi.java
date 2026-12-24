package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.contract.port.CommentSink;
import dev.codespire.contract.port.ForgeBodyLimit;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.contract.scm.InlineAnchor;
import dev.codespire.contract.scm.PostedReview;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ReviewSubmission;
import dev.codespire.contract.scm.ReviewSubmission.InlineComment;
import dev.codespire.contract.scm.Side;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The pull request review calls (ADR-047 §5.2): one POST carries verdict, body and inline comments.
 *
 * <p>Package-private: {@link GitHubCommentSink} is the port implementation and delegates here, so the
 * review calls do not grow that class past what a reader can hold.
 */
final class GitHubReviewApi {

    private static final int UNPROCESSABLE = 422;
    /** GitHub's wording for a verdict on one's own pull request, lower-cased at the comparison. */
    private static final String OWN_PULL_REQUEST = "own pull request";
    /** The states that carry a reviewer's standing on a pull request; COMMENTED replaces nothing. */
    private static final Set<String> STATE_REVIEWS = Set.of("APPROVED", "CHANGES_REQUESTED", "DISMISSED");

    private final GitHubClient client;

    GitHubReviewApi(GitHubClient client) {
        this.client = client;
    }

    PostedReview post(RepoRef repo, long prId, String headCommit, ReviewSubmission review) {
        Map<String, Object> body = new HashMap<>();
        body.put("commit_id", headCommit);
        body.put("event", review.verdict().name());
        body.put("body", fit(repo, prId, review.bodyMd()));
        List<Map<String, Object>> comments = new ArrayList<>();
        for (InlineComment comment : review.comments()) {
            Map<String, Object> inline = comment(comment);
            inline.put("body", fit(repo, prId, comment.bodyMd()));
            comments.add(inline);
        }
        body.put("comments", comments);
        String path = reviewsPath(repo, prId);
        JsonNode created;
        try {
            created = TimedCall.within(CommentSink.REVIEW_POST_TIMEOUT, "POST " + path,
                    () -> client.withRequestLimit(CommentSink.REVIEW_POST_TIMEOUT).postJson(path, body));
        } catch (GitHubApiException e) {
            throw classify(e, review);
        }
        String id = created.path("id").asText("");
        if (id.isBlank()) {
            throw new GitHubApiException(200, "POST", path, "2xx response carried no review id");
        }
        PostedReview bare = new PostedReview(id, review.verdict(), Map.of(), created.path("html_url").asText(null));
        return withThreads(reads(repo, prId), bare, review.comments());
    }

    /** The per-comment mapping {@code GitHubCommentSink.postInline} uses, without {@code commit_id} (top-level). */
    static Map<String, Object> comment(InlineComment comment) {
        InlineAnchor anchor = comment.anchor();
        boolean old = anchor.side() == Side.OLD;
        Map<String, Object> body = new HashMap<>();
        body.put("body", comment.bodyMd());
        body.put("path", anchor.path());
        body.put("side", old ? "LEFT" : "RIGHT");
        if (!old && anchor.endNewLine() != null && anchor.endNewLine() > anchor.newLine()) {
            body.put("start_line", anchor.newLine());
            body.put("start_side", "RIGHT");
            body.put("line", anchor.endNewLine());
        } else {
            body.put("line", old ? anchor.oldLine() : anchor.newLine());
        }
        return body;
    }

    /**
     * Which failure a 422 is (spec §5.2). The anchor error wording is not stable across the API's history,
     * so the rule is by shape: the self-authored wording, else any 422 on a review that carried comments.
     */
    private static RuntimeException classify(GitHubApiException e, ReviewSubmission review) {
        if (e.status() != UNPROCESSABLE) {
            return e;
        }
        String detail = e.getMessage() == null ? "" : e.getMessage().toLowerCase(Locale.ROOT);
        if (detail.contains(OWN_PULL_REQUEST)) {
            return new CommentSink.ReviewVerdictRefused(e.getMessage(), e);
        }
        if (!review.comments().isEmpty()) {
            return new CommentSink.ReviewAnchorRejected(e.getMessage(), e);
        }
        return e;
    }

    /** The bot's latest review of {@code headCommit} whose body starts with the submission's first line. */
    Optional<PostedReview> find(RepoRef repo, long prId, String headCommit, ReviewSubmission review, String botLogin) {
        if (botLogin == null || botLogin.isBlank()) {
            return Optional.empty();
        }
        String prefix = review.firstLine();
        GitHubReviewReads reads = reads(repo, prId);
        JsonNode found = null;
        for (JsonNode row : reads.reviews()) {
            if (botLogin.equals(row.path("user").path("login").asText(""))
                    && headCommit.equals(row.path("commit_id").asText(""))
                    && row.path("body").asText("").startsWith(prefix)) {
                found = row;
            }
        }
        if (found == null) {
            return Optional.empty();
        }
        PostedReview bare = new PostedReview(found.path("id").asText(), verdictOf(found.path("state").asText("")),
                Map.of(), found.path("html_url").asText(null));
        return Optional.of(withThreads(reads, bare, review.comments()));
    }

    static ReviewVerdict verdictOf(String state) {
        return switch (state) {
            case "APPROVED" -> ReviewVerdict.APPROVE;
            case "CHANGES_REQUESTED" -> ReviewVerdict.REQUEST_CHANGES;
            default -> ReviewVerdict.COMMENT;
        };
    }

    void updateBody(RepoRef repo, long prId, String reviewId, String bodyMd) {
        client.putJson(reviewsPath(repo, prId) + "/" + reviewId, Map.of("body", fit(repo, prId, bodyMd)));
    }

    /**
     * The most GitHub takes in one body, in UTF-8 bytes: it refuses a body over 65,536 by every error report, and no
     * document names the unit (docs/UNVERIFIED.md), so this keeps room to spare.
     */
    static final int BODY_LIMIT = 65_000;

    /** A body as GitHub accepts it: clipped to its limit, logged when cut (artyomsv/code-spire#529). */
    static String fit(RepoRef repo, long prId, String bodyMd) {
        return ForgeBodyLimit.fit(bodyMd, BODY_LIMIT, repo.full() + "#" + prId);
    }

    /**
     * D11. A reviewer's state on a pull request is its latest APPROVED / CHANGES_REQUESTED / DISMISSED
     * review (a COMMENTED one replaces nothing): when that is CHANGES_REQUESTED, dismiss it.
     */
    Optional<String> dismissChangesRequested(RepoRef repo, long prId, String botLogin, String message) {
        if (botLogin == null || botLogin.isBlank()) {
            return Optional.empty();
        }
        JsonNode latest = null;
        for (JsonNode row : reads(repo, prId).reviews()) {
            if (botLogin.equals(row.path("user").path("login").asText(""))
                    && STATE_REVIEWS.contains(row.path("state").asText(""))) {
                latest = row;
            }
        }
        if (latest == null || !"CHANGES_REQUESTED".equals(latest.path("state").asText(""))) {
            return Optional.empty();
        }
        String id = latest.path("id").asText();
        client.putJson(reviewsPath(repo, prId) + "/" + id + "/dismissals", Map.of("message", message));
        return Optional.of(id);
    }

    /** The reads of one look, which together take at most {@link CommentSink#REVIEW_READ_TIMEOUT}. */
    private GitHubReviewReads reads(RepoRef repo, long prId) {
        return new GitHubReviewReads(client, pullPath(repo, prId), CommentSink.REVIEW_READ_TIMEOUT);
    }

    /** {@code bare} with the threads of its comments. The review is on GitHub, so a failed read keeps it. */
    private static PostedReview withThreads(GitHubReviewReads reads, PostedReview bare, List<InlineComment> comments) {
        try {
            return new PostedReview(bare.reviewRef(), bare.verdict(), reads.threads(bare.reviewRef(), comments),
                    bare.reviewUrl());
        } catch (RuntimeException unread) {
            throw new CommentSink.ReviewThreadsUnread(bare, unread);
        }
    }

    private static String reviewsPath(RepoRef repo, long prId) {
        return pullPath(repo, prId) + "/reviews";
    }

    private static String pullPath(RepoRef repo, long prId) {
        return "/repos/" + repo.full() + "/pulls/" + prId;
    }
}
