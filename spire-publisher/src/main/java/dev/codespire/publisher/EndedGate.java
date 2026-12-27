package dev.codespire.publisher;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The gate of a held build whose agent has ended ({@code spire-publish-held --agent-ended}): it runs after the agent, not
 * beside it, so nothing is waited for, whether the agent wrote DONE or was stopped before it could. It gates every bundle
 * in order and reports the checkpoint, as the held publisher does beside an agent. It never pushes: the one path that
 * pushes a whole handoff, {@link PublishCycle#handleAll}, is not called here.
 *
 * <p>With no build to report it says so. Silence would read the same as a log that was lost, and the run worker makes a
 * second gate for such a log.
 */
final class EndedGate {
    private EndedGate() {
    }

    /** @return whether every bundle passed the gate */
    static boolean gate(Path handoff, PublishCycle cycle, OutcomeWriter outcome) throws IOException {
        // The watcher reads a missing directory as "nothing yet". Here that would report a disk that is not mounted as
        // a build that committed nothing.
        if (!Files.isDirectory(handoff)) {
            throw new NotDirectoryException(handoff.toString());
        }
        List<Path> bundles = new ArrayList<>();
        new HandoffWatcher(handoff).poll(bundles::add);
        // First, because a refused build is explained by it too: what the agent left, and why.
        HandoffReport.stepSummary(handoff, outcome);
        for (Path bundle : bundles) {
            if (!cycle.handle(bundle)) {
                return false;
            }
        }
        boolean isEmptyStep = cycle.reportEmpty();
        boolean isClean = cycle.finish();
        if (isClean && cycle.checkpoint() != null) {
            // Once more: the lines of a large build can fill the log, which then begins anew and has lost the first one.
            HandoffReport.stepSummary(handoff, outcome);
        } else if (isClean && !isEmptyStep) {
            outcome.nothingToPublish();
        }
        return isClean;
    }
}
