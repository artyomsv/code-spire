package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.orchestrator.work.WorkPushes.Kind;
import dev.codespire.orchestrator.work.WorkPushes.Push;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The pushes on the item page, from the history that production writes. */
@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkPushesIT extends WorkReviewFixFixture {
    @Inject WorkItemResource items;

    private List<Push> pushes(String id) {
        return items.get(id).pushes();
    }

    private List<String> heads(String id) {
        return pushes(id).stream().map(Push::head).toList();
    }

    @Test
    void aRepairIsAPushFromItsDeliveryOnAndNotWhileItIsBuiltOrVerified() throws Exception {
        String id = delivered(61);
        assertEquals(List.of(HEAD), heads(id));
        assertEquals(Kind.BUILD, pushes(id).getFirst().kind());
        assertNull(pushes(id).getFirst().request());
        RunCommand.ExecuteWorkRun fix = firstBatch(id);
        assertEquals(List.of(HEAD), heads(id), "the repair builds");
        UUID attempt = built(id, fix, FIXED);
        assertEquals(List.of(HEAD), heads(id), "it is verified and held");
        pushed(id, fix, attempt);
        assertEquals(List.of(HEAD, FIXED), heads(id), "it waits for its review");
        Push repair = pushes(id).getLast();
        assertEquals(new Push(FIXED, fix.runId(), Kind.REVIEW_FIX, UUID.fromString(batchColumn(id, 1, "fix_id")), repair.at(), null, null), repair);
    }

    @Test
    void aFailedRepairPushedNothing() throws Exception {
        assertEquals(List.of(HEAD), heads(handedAfterAFailedRun()));
    }

    @Test
    void aLandFixIsNamedAsOneAndALaterRepairIsNot() throws Exception {
        String id = approved();
        openAt(HEAD, "unstable", "failure");
        land.drain();
        RunCommand.ExecuteWorkRun fix = dispatchedFix();
        assertEquals(List.of(Kind.BUILD), pushes(id).stream().map(Push::kind).toList(), "the first build is no land fix");
        pushed(id, fix, built(id, fix, FIXED));
        assertEquals(List.of(Kind.BUILD, Kind.LAND_FIX), pushes(id).stream().map(Push::kind).toList());
        assertEquals("land_checks_failed", pushes(id).getFirst().landFix(), "the checks of the build failed at land");
        assertNull(pushes(id).getLast().landFix());
        reviewedAt(id, FIXED, blocker("TEST unresolved blocker"));
        observer.advance(id);
        RunCommand.ExecuteWorkRun repair = dispatchedFix();
        pushed(id, repair, built(id, repair, SECOND));
        assertEquals(List.of(Kind.BUILD, Kind.LAND_FIX, Kind.REVIEW_FIX), pushes(id).stream().map(Push::kind).toList());
        assertEquals(List.of(HEAD, FIXED, SECOND), heads(id));
    }

    @Test
    void aPersonsCommitIsNoPushOfTheFactory() throws Exception {
        assertEquals(List.of(HEAD), heads(personsCommitAtReview()));
    }
}
