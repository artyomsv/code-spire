package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.IntegrationEvent.CloseReason;
import dev.codespire.orchestrator.TestRepositoryProjection;
import dev.codespire.orchestrator.factory.FixTargets;
import dev.codespire.orchestrator.pipeline.FoundPullRequestCloses;
import dev.codespire.orchestrator.pipeline.PullRequestAuthors;
import dev.codespire.orchestrator.policy.ReviewPolicy;
import dev.codespire.orchestrator.readmodel.CheckCounts;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.settings.AutomaticRestart;
import dev.codespire.orchestrator.settings.AutomaticRestartSettings;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** What the check-wait tests record, and the read model that records it; the real one opens a database. */
abstract class ChecksWaitFakes {

    final List<ActionCommand> emitted = new ArrayList<>();
    final List<RecordCommand> recorded = new ArrayList<>();
    final List<String> statuses = new ArrayList<>();
    final List<String> history = new ArrayList<>();
    /** Each history line's detail, in the order of {@link #history}. */
    final List<String> historyDetails = new ArrayList<>();
    final List<String> reads = new ArrayList<>();
    final List<String> notes = new ArrayList<>();
    /** Each read's failure as recorded on the wait, null for a read that answered. */
    final List<String> readFailures = new ArrayList<>();
    /** The check counts stored, as {@code waiting:done/failed/total} or {@code skipped:...}; null counts as is. */
    final List<String> counted = new ArrayList<>();
    /** The pull request's state on the review row, which a revival reads. */
    String prState = "OPEN";
    /** The Automatic restart settings; empty when they cannot be read. */
    Optional<AutomaticRestart> restartValues = Optional.of(AutomaticRestart.DEFAULT);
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
    /** The last report of the pull request that was handled. */
    long lastReport = 1;
    /** The closes sent, as {@code report:reason:how}. */
    final List<String> sentCloses = new ArrayList<>();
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
        AutomaticReviewGate gate = new AutomaticReviewGate();
        revival.automatic = gate;
        gate.projection = recordingProjection();
        gate.targets = openedAs();
        gate.policy = new ReviewPolicy() {
            @Override
            public boolean observeOnly() {
                return observeOnly;
            }
        };
        gate.authors = new PullRequestAuthors() {
            @Override
            public boolean admitsStoredAuthor(String reviewId) {
                return authorAdmitted;
            }
        };
        revival.header = new RevivalHeader() {
            @Override
            public void start(Round round, String note) {
                Runnable once = duringHeader;
                duringHeader = null;
                if (once != null) once.run();
                statuses.add("reviewing");
                notes.add(note);
                headers.add(round.head() + "#" + round.number());
            }
        };
        revival.claims = createRecordingClaims();
    }

    /** The real one opens a database. */
    RevivedHeadClaims createRecordingClaims() {
        return new RevivedHeadClaims() {
            @Override
            public void clear(String reviewId, String head) {
                clearedClaims.add(head);
            }

            @Override
            public void clearBefore(String reviewId, String head, int round) {
                clearedClaims.add(head + "#" + round);
            }
        };
    }

    /** The real one opens a database; a revival reads only the pull request's state. */
    private FixTargets openedAs() {
        return new FixTargets() {
            @Override
            public Optional<PushTarget> forReview(String reviewId) {
                return Optional.of(new PushTarget("github", "TEST-owner", "TEST-repo", 7L, "TEST-feature", "TEST-main",
                        "a".repeat(40), prState, true));
            }
        };
    }

    /** The real one opens a database. */
    ChecksProgress recordingProgress() {
        return new ChecksProgress() {
            @Override
            public void waiting(ChecksWait.Run run, CheckCounts counts) {
                counted.add("waiting:" + said(counts));
            }

            @Override
            public void skipped(ChecksWait.Run run, CheckCounts counts) {
                counted.add("skipped:" + said(counts));
            }
        };
    }

    private static String said(CheckCounts counts) {
        if (counts == null) return "unknown";
        String said = counts.done() + "/" + counts.failed() + "/" + counts.total();
        return counts.scope() == null ? said : said + " " + counts.scope();
    }

    /** The real one reads the review row and sends on Kafka. */
    FoundPullRequestCloses recordingCloses() {
        return new FoundPullRequestCloses() {
            @Override
            public Asked before(UUID repositoryId, String reviewId) {
                return new Asked(repositoryId, reviewId, lastReport);
            }

            @Override
            public void send(Asked asked, CloseReason reason, String how) {
                sentCloses.add(asked.lastReport() + ":" + reason + ":" + how);
            }
        };
    }

    AutomaticRestartSettings restartSettings() {
        return new AutomaticRestartSettings() {
            @Override
            public Optional<AutomaticRestart> current() {
                return restartValues;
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
                historyDetails.add(detail);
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
