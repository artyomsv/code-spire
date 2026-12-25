package dev.codespire.worksource;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

    /** Only the GitHub client takes a request meter. */
    @Test
    void onlyAGitHubSourceIsCounted() {
        assertTrue(WorkSourceType.GITHUB.countsRequests());
        assertFalse(WorkSourceType.GITLAB.countsRequests());
        assertFalse(WorkSourceType.JIRA.countsRequests());
    }

    /** A Jira client reads its project and then the server, which says whether it is Cloud. */
    @Test
    void aScanCountsWhatOpeningAClientSends() {
        assertEquals(2, WorkSourceType.JIRA.requestsToOpen());
        assertEquals(1, WorkSourceType.GITHUB.requestsToOpen());
        assertEquals(1, WorkSourceType.GITLAB.requestsToOpen());
    }
}
