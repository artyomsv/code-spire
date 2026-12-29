package dev.codespire.orchestrator.provider;

import dev.codespire.contract.port.PullRequestLander;
import dev.codespire.contract.scm.RepoRef;

/**
 * A forge's pull request reader with its write methods left at the port's refusing defaults: the reviewer's token is
 * never asked to merge or delete. Every read the review wait and the hourly close check make is forwarded; one left out
 * would silently answer with the port's default (review of PR artyomsv/code-spire#544).
 */
public final class ReadOnlyLander implements PullRequestLander {

    private final PullRequestLander lander;

    public ReadOnlyLander(PullRequestLander lander) {
        this.lander = lander;
    }

    @Override
    public boolean available() {
        return lander.available();
    }

    @Override
    public OpenPullRequests openPullRequests(RepoRef repo) {
        return lander.openPullRequests(repo);
    }

    @Override
    public PullRequestPhase phaseOf(RepoRef repo, long pullRequest) {
        return lander.phaseOf(repo, pullRequest);
    }

    @Override
    public LandState read(RepoRef repo, long pullRequest) {
        return lander.read(repo, pullRequest);
    }

    @Override
    public LandState readForDisplay(RepoRef repo, long pullRequest) {
        return lander.readForDisplay(repo, pullRequest);
    }

    @Override
    public ReviewChecks readForReview(ReviewRead read) {
        return lander.readForReview(read);
    }

    @Override
    public MergeBlocks blocks(RepoRef repo, long pullRequest, LandState state) {
        return lander.blocks(repo, pullRequest, state);
    }
}
