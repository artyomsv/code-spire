package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.RecordCommand;
import dev.codespire.orchestrator.TestRepositoryProjection;
import dev.codespire.orchestrator.pipeline.PullRequestAuthors;
import dev.codespire.orchestrator.policy.ReviewPolicy;
import dev.codespire.orchestrator.readmodel.ReviewProjection;

import java.util.ArrayList;
import java.util.List;

/** What the check-wait tests record, and the read model that records it; the real one opens a database. */
abstract class ChecksWaitFakes {

    final List<ActionCommand> emitted = new ArrayList<>();
    final List<RecordCommand> recorded = new ArrayList<>();
    final List<String> statuses = new ArrayList<>();
    final List<String> history = new ArrayList<>();
    final List<String> reads = new ArrayList<>();
    final List<String> notes = new ArrayList<>();
    /** Each read's failure as recorded on the wait, null for a read that answered. */
    final List<String> readFailures = new ArrayList<>();
    /** Whether the review is archived. */
    boolean archived;
    /** The deployment's Observe mode, which an automatic revival honours. */
    boolean observeOnly;
    /** Whether the selected reviewer's allowlist admits the review's stored author now. */
    boolean authorAdmitted = true;
    /** Runs once inside the next revival header write: after the aggregate accepted the round, before its start. */
    Runnable duringHeader;
    /** The revival headers written, as {@code head#round}. */
    final List<String> headers = new ArrayList<>();
    /** The heads whose worker claims a revival cleared, in order. */
    final List<String> clearedClaims = new ArrayList<>();

    List<ActionCommand.FetchDiff> fetches() {
        return emitted.stream().filter(ActionCommand.FetchDiff.class::isInstance)
                .map(ActionCommand.FetchDiff.class::cast).toList();
    }

    List<ActionCommand.LabelChecksFailed> labels() {
        return emitted.stream().filter(ActionCommand.LabelChecksFailed.class::isInstance)
                .map(ActionCommand.LabelChecksFailed.class::cast).toList();
    }

    long skips() {
        return recorded.stream().filter(RecordCommand.SkipReview.class::isInstance).count();
    }

    static ChecksVerdict green() {
        return new ChecksVerdict(ChecksVerdict.Kind.GREEN, List.of());
    }

    static ChecksVerdict red(String... failed) {
        return new ChecksVerdict(ChecksVerdict.Kind.RED, List.of(failed));
    }

    /** The gates a revival checks beyond the review row, each a database read in production. */
    void wireRevivalGates(SkippedRunRevival revival) {
        revival.policy = new ReviewPolicy() {
            @Override
            public boolean observeOnly() {
                return observeOnly;
            }
        };
        revival.authors = new PullRequestAuthors() {
            @Override
            public boolean admitsStoredAuthor(String reviewId) {
                return authorAdmitted;
            }
        };
        revival.header = new RevivalHeader() {
            @Override
            public void start(String reviewId, String head, int round) {
                Runnable once = duringHeader;
                duringHeader = null;
                if (once != null) once.run();
                statuses.add("reviewing");
                notes.add(SkippedRunRevival.NOTE);
                headers.add(head + "#" + round);
            }
        };
        revival.claims = new RevivedHeadClaims() {
            @Override
            public void clear(String reviewId, String head) {
                clearedClaims.add(head);
            }
        };
    }

    ReviewProjection recordingProjection() {
        return new TestRepositoryProjection() {
            @Override
            public void updateStatus(String reviewId, String status) {
                statuses.add(status);
            }

            @Override
            public void updateStatus(String reviewId, String status, int stage) {
                statuses.add(status);
            }

            @Override
            public void appendEvent(String reviewId, String lane, String type, String detail) {
                history.add(type);
            }

            @Override
            public void setNote(String reviewId, String text) {
                notes.add(text);
            }

            /** The dashboard push after the store showed the review waiting. */
            @Override
            public void touch(String reviewId) {
            }

            @Override
            public boolean archived(String reviewId) {
                return archived;
            }

        };
    }
}
