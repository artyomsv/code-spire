package dev.codespire.scm.github;

import dev.codespire.contract.port.CommentSink;
import dev.codespire.contract.scm.InlineAnchor;
import dev.codespire.contract.scm.PostedReview;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ReviewSubmission;

import java.util.Optional;

/** GitHub's native review operations share the bot identity used by comment threads. */
abstract class GitHubNativeReviews implements CommentSink {
    final GitHubBotLogin login;
    private final GitHubReviewApi reviews;

    GitHubNativeReviews(GitHubClient client, String botLogin) {
        login = new GitHubBotLogin(client, botLogin);
        reviews = new GitHubReviewApi(client);
    }

    @Override
    public Optional<ReviewLimits> reviewLimits() {
        return Optional.of(new ReviewLimits(50, GitHubReviewApi.BODY_LIMIT, java.time.Duration.ofSeconds(60)));
    }


    @Override
    public Optional<PostedReview> findReview(RepoRef repo, long prId, String headCommit, ReviewSubmission review) {
        return reviews.find(repo, prId, headCommit, review, login.toFindReviews());
    }

    @Override
    public Optional<String> findInline(RepoRef repo, long prId, String headCommit, InlineAnchor anchor, String marker) {
        return reviews.findInline(repo, prId, new GitHubReviewApi.InlineLookup(
                headCommit, anchor, marker, login.toFindReviews()));
    }

    @Override
    public Optional<PostedReview> postReview(RepoRef repo, long prId, String headCommit, ReviewSubmission review) {
        return Optional.of(reviews.post(repo, prId, headCommit, review));
    }

    @Override
    public void updateReviewBody(RepoRef repo, long prId, String reviewRef, String bodyMd) {
        reviews.updateBody(repo, prId, reviewRef, bodyMd);
    }

    @Override
    public Optional<String> dismissOwnChangesRequested(RepoRef repo, long prId, String message) {
        return reviews.dismissChangesRequested(repo, prId, login.orEmpty(), message);
    }

}
