package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.work.WorkItemEvent;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkReviewFixHistoryIT extends WorkReviewFixFixture {
    @Test
    void failedPushKeepsTheRoundAndItsRunWithoutAVerdict() throws Exception {
        String id = delivered(61);
        WorkItemEvent original = store.load(id);
        RunCommand.ExecuteWorkRun fix = firstBatch(id);
        pushed(id, fix, built(id, fix, FIXED));
        List<WorkItemEvent> facts = WorkItemTransitions.facts(store.history(id));
        try (Connection c = dataSource.getConnection()) {
            List<WorkItemEvent> unchanged = new ArrayList<>(facts);
            unchanged.add(original);
            assertFalse(WorkReviewFixPush.ciFailed(c, unchanged, review));
            assertFalse(WorkReviewFixPush.ciFailed(c, facts, "TEST-other-review"));
            assertTrue(WorkReviewFixPush.ciFailed(c, facts, review));
            assertFalse(WorkReviewFixPush.ciFailed(c, facts, review));
        }
        WorkReviewFixResource.Round round = fixResource.get(id).rounds().getFirst();
        assertEquals("ci_failed", round.state());
        assertEquals("findings", round.targetKind());
        assertEquals(HEAD, round.reviewedHead());
        assertEquals(FIXED, round.fixedHead());
        assertNull(round.stillOpen());
        assertEquals(fix.runId(), round.runId());
        assertEquals("PASSED", round.verification());
        assertEquals("TEST unresolved blocker", round.targets().getFirst().message());
    }

    @Test
    void onlyTheRequestedBatchOnTheOriginalHeadCanClose() throws Exception {
        String id = delivered(61);
        RunCommand.ExecuteWorkRun fix = firstBatch(id);
        pushed(id, fix, built(id, fix, FIXED));
        List<WorkItemEvent> facts = WorkItemTransitions.facts(store.history(id));
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            for (String mismatch : List.of("work_item_id='TEST-other'", "generation=generation+1", "pr_number=pr_number+1",
                    "fix_id=gen_random_uuid()", "reviewed_head='TEST-other'", "state='done'", "state='handed'", "state='ended'")) {
                rejectMismatch(c, facts, mismatch);
            }
            assertTrue(WorkReviewFixPush.ciFailed(c, facts, review));
            c.rollback();
        }
    }

    private void rejectMismatch(Connection c, List<WorkItemEvent> facts, String mismatch) throws Exception {
        try (PreparedStatement ps = c.prepareStatement("UPDATE work_review_fix SET " + mismatch + " WHERE work_item_id=?")) {
            ps.setString(1, facts.getLast().workItemId());
            assertEquals(1, ps.executeUpdate());
            assertFalse(WorkReviewFixPush.ciFailed(c, facts, review), mismatch);
        } finally {
            c.rollback();
        }
    }

    @Test
    void hostileNamesNeverReachTheView() {
        for (String name : List.of("TEST-private\njob", "<script>TEST-private", "Bearer TEST-private",
                "ghp_TEST-private", "github_pat_TEST-private", "other_PAT_TEST-private", "x".repeat(161), "TEST-private\u202e")) {
            var check = WorkReviewFixResource.Outstanding.of(3, name, CheckCause.RUNNER_LOST);
            assertEquals("Check 3", check.name());
            assertEquals(CheckCause.RUNNER_LOST.explanation(), check.explanation());
        }
    }

    @Test
    void checkHistoryShowsOnlyTargetNumbers() throws Exception {
        String id = delivered(61);
        WorkItemEvent item = store.load(id);
        UUID fix = UUID.randomUUID();
        WorkReviewFixPrompt.Target target = new WorkReviewFixPrompt.Target(1, "TEST-private-key", "BLOCKER",
                "TEST-private-job", "TEST-private-log", null, true);
        try (Connection c = dataSource.getConnection()) {
            reviewFixes.insert(c, new WorkReviewFixRows.Row(fix, item, "TEST-review", HEAD, "fixing",
                    null, null, List.of(target), false, "checks", null));
            reviewFixes.recordLeft(c, fix, List.of(new WorkReviewFixPrompt.Left(1, "TEST-private-reason")));
        }
        WorkReviewFixResource.Round round = fixResource.get(id).rounds().getFirst();
        assertEquals("checks", round.targetKind());
        assertEquals("Check 1", round.targets().getFirst().location());
        assertEquals(1, round.left().getFirst().number());
        assertEquals(List.of(new WorkReviewFixResource.Outstanding(1, "Check 1", CheckCause.UNKNOWN,
                "The cause is unknown.")), round.outstanding());
        assertFalse(round.toString().contains("TEST-private"));
        assertEquals(target, reviewFixes.list(id, item.generation()).getFirst().targets().getFirst());
    }
}
