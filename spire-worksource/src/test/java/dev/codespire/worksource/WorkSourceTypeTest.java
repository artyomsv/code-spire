package dev.codespire.worksource;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkSourceTypeTest {

    @Test
    void onlyATrackerWithNoSignedCommentDeliveryMayPoll() {
        assertTrue(WorkSourceType.JIRA.mayPollActivities());
        assertFalse(WorkSourceType.GITHUB.mayPollActivities());
        assertFalse(WorkSourceType.GITLAB.mayPollActivities());
    }

    /** A guest of a private GitLab project reads its issues and not its merge requests. */
    @Test
    void onlyAForgeWithOneSetOfReadersMayAnswerAPullRequestOnATicket() {
        assertTrue(WorkSourceType.GITHUB.pullRequestsHaveTheReadersOfTickets());
        assertFalse(WorkSourceType.GITLAB.pullRequestsHaveTheReadersOfTickets());
        assertFalse(WorkSourceType.JIRA.pullRequestsHaveTheReadersOfTickets());
    }
}
