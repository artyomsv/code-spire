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

    /** The pull request's files at {@code commit}; null when {@code diff} has no delta, or the read failed or was cut. */
    static List<FilePatch> files(DiffSource source, RepoRef repo, long prId, String commit, InterHeadDiff diff) {
        if (!(diff instanceof InterHeadDiff.Changed)) {
            return null;
        }
        try {
            Diff pullRequest = source.fetchDiff(repo, prId, commit);
            return pullRequest == null || pullRequest.truncated() ? null : pullRequest.files();
        } catch (RuntimeException e) {
            LOG.infof("The diff of pull request %d at %s is unavailable for the scope bound (%s): the delta is the "
                    + "compare alone", prId, commit, e.getMessage());
            return null;
        }
    }
}
