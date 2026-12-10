package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.IntegrationEvent.ChecksChanged;
import dev.codespire.contract.lifecycle.ReviewState;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** A review whose round 1 on {@code HEAD} waited, read red and was skipped, and the reads that may revive it. */
abstract class SkippedRunFixture extends ChecksWaitFixture {

    /** Round 1 on {@code HEAD} waited, read red and was skipped. */
    ChecksWait skipped() {
        requestRun(HEAD);
        verdict = red("TEST-java-kotlin");
        wake(HEAD);
        assertEquals(ReviewState.Status.CANCELLED, state.status());
        ChecksWait row = waits.rowOf(REVIEW_ID);
        assertEquals(ChecksWait.Stage.SKIPPED, row.stage());
        return row;
    }

    void wake(String head) {
        resolver().wake(REPOSITORY_ID, new ChecksChanged(REPO, head));
    }

    /** Every run request the aggregate was asked for: a push, a re-run or a revival. */
    List<RecordCommand.RunRequest> runRequests() {
        return recorded.stream().filter(RecordCommand.RunRequest.class::isInstance)
                .map(RecordCommand.RunRequest.class::cast).toList();
    }

    List<RecordCommand.ReviveReview> revivals() {
        return recorded.stream().filter(RecordCommand.ReviveReview.class::isInstance)
                .map(RecordCommand.ReviveReview.class::cast).toList();
    }

    ChecksWait.Stage stage() {
        return waits.rowOf(REVIEW_ID).stage();
    }
}
