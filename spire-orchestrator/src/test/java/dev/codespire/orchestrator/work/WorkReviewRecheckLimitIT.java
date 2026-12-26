package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkProgress;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** A Recheck of an item with checks left and a limit used up: only a repair needs a repair (artyomsv/code-spire#767). */
@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkReviewRecheckLimitIT extends WorkReviewRecheckFixture {
    /** The repair that left the checks was the item's last one. */
    private String checksLeftByTheLastRepair() throws Exception {
        String id = delivered(61);
        repairsUsed(id, WorkProgress.REPAIRS_PER_ITEM - 1);
        mixed(id);
        assertEquals(WorkProgress.REPAIRS_PER_ITEM, store.load(id).progress().repairs());
        return id;
    }

    private void refused(String id, String limit) {
        int revision = store.history(id).size();
        WorkItemTransitions.Outcome outcome = transitions.resume(id, revision, false);
        assertEquals(409, outcome.status(), outcome.reason());
        assertEquals("review_fix_item_limit_reached", outcome.reason());
        assertEquals(limit, outcome.detail());
        assertEquals(revision, store.history(id).size(), "nothing is written");
        handedAtReview(id, "review_fix_checks_left", HEAD);
    }

    @Test void aReviewThatPassedNeedsNoRepair() throws Exception {
        String id = checksLeftByTheLastRepair();
        reviewedAt(id, HEAD);
        WorkItemTransitions.Outcome outcome = transitions.resume(id, store.history(id).size(), false);
        assertEquals(200, outcome.status(), outcome.reason());
        observer.advance(id);
        WorkItemEvent item = store.load(id);
        assertEquals("land", item.phase(), item.reason());
        assertEquals("waiting_approval", item.workflowStatus(), item.reason());
        assertEquals(WorkProgress.REPAIRS_PER_ITEM, item.progress().repairs());
        assertEquals(2, heldCommands.size(), "the plan's build and the last repair");
    }

    @Test void aReviewThatWaitsOnAConflictNeedsARepair() throws Exception {
        String id = checksLeftByTheLastRepair();
        waitingOnConflict(id);
        refused(id, "maxRepairsPerItem");
    }

    /** The review passed, so no repair is needed; the item has no time left for anything. */
    @Test void timeThatIsUsedUpStopsAReviewThatPassedToo() throws Exception {
        String id = delivered(61);
        wallUsed(id, store.load(id).policy().limits().maxWallClockSeconds() - 9);
        mixed(id);
        reviewedAt(id, HEAD);
        refused(id, "maxWallClockSeconds");
    }
}
