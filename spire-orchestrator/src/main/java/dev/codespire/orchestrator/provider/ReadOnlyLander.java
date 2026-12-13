package dev.codespire.orchestrator.provider;

import dev.codespire.contract.port.PullRequestLander;
import dev.codespire.contract.scm.RepoRef;

/**
 * A forge's pull request reader with its write methods left at the port's refusing defaults: the reviewer's token is
 * never asked to merge or delete. Every read the review wait makes is forwarded; one left out would silently answer
 * with the port's default (review of PR artyomsv/code-spire#544).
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
    public LandState read(RepoRef repo, long pullRequest) {
        return lander.read(repo, pullRequest);
    }

    @Override
    public LandState readState(RepoRef repo, long pullRequest) {
        return lander.readState(repo, pullRequest);
    }

    @Override
    public CheckSummary requiredChecks(RepoRef repo, long pullRequest, String head) {
        return lander.requiredChecks(repo, pullRequest, head);
    }
}
