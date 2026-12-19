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
}
