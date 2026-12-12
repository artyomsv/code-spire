package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.command.RecordCommand.RecordFindingDeclined;
import dev.codespire.contract.event.DomainEvent;
import dev.codespire.contract.event.DomainEvent.FindingDeclined;
import dev.codespire.contract.review.Decline;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.Severity;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.readmodel.FindingProjection;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Round-aware re-review, slice 3: a decline is recorded on the stream and closed in the read models, never for a
 * BLOCKER or a thread with no finding. The fakes override every method the recorder reaches, so no database is
 * opened (CLAUDE.md, saga test fakes).
 */
class DeclineRecorderTest {

    private static final String REVIEW = "review::TEST-ws/TEST-repo#7";
    private static final Decline BY_DEV = new Decline(Decline.Source.REPLY, "TEST-dev", "dev");

    private final List<RecordCommand> commands = new ArrayList<>();
    private final List<FindingDeclined> marked = new ArrayList<>();
    private final List<ReviewProjection.Declined> closed = new ArrayList<>();
    private final Map<String, FindingProjection.TargetFinding> rows = new HashMap<>();

    private final DeclineRecorder recorder = new DeclineRecorder(new DeclineRecorder.Sinks(
            new ReviewLifecycleService() {
                @Override
                public List<DomainEvent> handle(String reviewId, RecordCommand command) {
                    commands.add(command);
                    return List.of();
                }
            },
            new FindingProjection() {
                @Override
                public Optional<TargetFinding> findByThread(String reviewId, String threadRef) {
                    return Optional.ofNullable(rows.get(threadRef));
                }

                @Override
                public void recordDeclined(String reviewId, FindingDeclined declined) {
                    marked.add(declined);
                }
            },
            new ReviewProjection() {
                @Override
                public void recordDeclined(String reviewId, Declined declined) {
                    closed.add(declined);
                }
            }));

    private void row(String thread, Severity severity) {
        rows.put(thread, new FindingProjection.TargetFinding(1L, 2, "src/A.java", 4, 4, severity.name(), null,
                "review"));
    }

    @Test
    void aDeclineIsRecordedAndClosed() {
        row("t-1", Severity.MAJOR);

        recorder.record(REVIEW, new DeclineRecorder.Seen("t-1", BY_DEV, DeclineRecorder.WITHDRAWN_NOTE), 3);

        RecordFindingDeclined command = (RecordFindingDeclined) commands.getFirst();
        assertEquals("t-1", command.threadRef().value());
        assertEquals(Severity.MAJOR, command.severity());
        assertEquals("TEST-dev", command.actorId());
        assertEquals(3, command.reviewRound());
        assertEquals(1, marked.size());
        assertEquals(new ReviewProjection.Declined("t-1", "src/A.java:4", Severity.MAJOR,
                DeclineRecorder.WITHDRAWN_NOTE, BY_DEV), closed.getFirst());
    }

    @Test
    void aBlockerWithdrawalChangesNothing() {
        row("t-1", Severity.BLOCKER);

        recorder.record(REVIEW, new DeclineRecorder.Seen("t-1", BY_DEV, DeclineRecorder.WITHDRAWN_NOTE), 3);

        assertTrue(commands.isEmpty() && marked.isEmpty() && closed.isEmpty());
    }

    @Test
    void anUnknownThreadChangesNothing() {
        recorder.record(REVIEW, new DeclineRecorder.Seen("t-9", BY_DEV, DeclineRecorder.WITHDRAWN_NOTE), 3);

        assertTrue(commands.isEmpty() && marked.isEmpty() && closed.isEmpty());
    }

    @Test
    void onlyAVerdictThatNamesWhoDeclinedIsRecorded() {
        row("t-1", Severity.MINOR);
        row("t-2", Severity.MINOR);

        recorder.recordVerdicts(REVIEW, List.of(
                new FindingVerdict("t-1", "src/A.java", 4, FindingVerdict.Status.ACKNOWLEDGED, "TEST")
                        .withDecline(new Decline(Decline.Source.RECONCILE, "TEST-dev", "dev")),
                new FindingVerdict("t-2", "src/A.java", 9, FindingVerdict.Status.ACKNOWLEDGED, "TEST"),
                new FindingVerdict("t-3", "src/A.java", 12, FindingVerdict.Status.RESOLVED, "TEST")), 2);

        assertEquals(1, commands.size());
        assertEquals(Decline.Source.RECONCILE, ((RecordFindingDeclined) commands.getFirst()).source());
    }
}
