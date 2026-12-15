package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.runtime.LogChannel;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunRuntime;
import java.util.Optional;
import org.jboss.logging.Logger;

/**
 * A second look at the publisher's log, once, for a read-only unit whose live follow ended without its answer.
 *
 * <p>The live follow can break (a dropped stream, an API server restart) while the publisher still prints the answer;
 * the run then reported {@code ARTIFACT_MISSING}, which nothing restarts, for an answer that was paid for and printed
 * (artyomsv/code-spire#555). Read after salvage and before destroy, while the unit's log exists, and parsed by the same
 * {@link PublisherOutcome} as the live lines. The whole log replaces the live outcome only when it carries an answer or
 * its over-cap mark; otherwise, and when the read fails, the live outcome stands.
 */
final class PublisherReread {

    private static final Logger LOG = Logger.getLogger(PublisherReread.class);

    private final RunRuntime runtime;

    private final RunHandle handle;

    PublisherReread(RunRuntime runtime, RunHandle handle) {
        this.runtime = runtime;
        this.handle = handle;
    }

    /** The live outcome, or the one read again from the publisher's whole log when only that one has the answer. */
    PublisherOutcome of(PublisherOutcome live, RunCommand wrapper) {
        if (!expectsAnswer(wrapper) || hasAnswer(live)) {
            return live;
        }
        Optional<String> log = readLog();
        if (log.isEmpty()) {
            return live;
        }
        PublisherOutcome reread = PublisherOutcome.forUnit(wrapper);
        log.orElseThrow().lines().forEach(reread::accept);
        return hasAnswer(reread) ? reread : live;
    }

    /** A specification or plan run, or a review run: the units whose result is the artifact they hand over. */
    private static boolean expectsAnswer(RunCommand wrapper) {
        return wrapper instanceof RunCommand.ExecuteWorkDraftRun || ReviewWrappers.reviewOf(wrapper) != null;
    }

    private static boolean hasAnswer(PublisherOutcome outcome) {
        return outcome.artifact().isPresent() || outcome.artifactOverCap();
    }

    private Optional<String> readLog() {
        try {
            return runtime.readLog(handle, LogChannel.PUBLISHER);
        } catch (RuntimeException e) {
            LOG.warnf("run %s: the publisher's log could not be read again (%s); the live read decides",
                    handle.runId(), e.getMessage());
            return Optional.empty();
        }
    }
}
