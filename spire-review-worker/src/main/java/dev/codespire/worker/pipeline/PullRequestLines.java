package dev.codespire.worker.pipeline;

import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.FilePatch;
import dev.codespire.contract.scm.RepoRef;
import org.jboss.logging.Logger;

import java.util.List;

/**
 * The pull request's own files, for the paths that do not already hold its diff (the harness finish and the agent
 * merge): read only when there is a delta to limit, and {@code null} (fail open) when it cannot be read whole.
 */
final class PullRequestLines {

    private static final Logger LOG = Logger.getLogger(PullRequestLines.class);

    private PullRequestLines() {
    }

    /**
     * The pull request's files at {@code commit}; null when {@code diff} has no delta to limit or recover (anything but
     * a {@code Changed} or a rewritten {@code Unreachable}), or the read failed or was cut.
     */
    static List<FilePatch> files(DiffSource source, RepoRef repo, long prId, String commit, InterHeadDiff diff) {
        boolean rewritten = diff instanceof InterHeadDiff.Unreachable unreachable && unreachable.rewritten();
        if (!(diff instanceof InterHeadDiff.Changed) && !rewritten) {
            return null;
        }
        try {
            Diff pullRequest = source.fetchDiff(repo, prId, commit);
            boolean usable = pullRequest != null && !pullRequest.truncated()
                    && Commits.matches(pullRequest.headCommit(), commit); // a snapshot of another head says nothing
            return usable ? pullRequest.files() : null;
        } catch (RuntimeException e) { // the class only: a forge's error body may quote a credential
            LOG.infof("The diff of pull request %d at %s is unavailable for the scope bound (%s): the delta is the "
                    + "compare alone", prId, commit, e.getClass().getSimpleName());
            return null;
        }
    }
}
