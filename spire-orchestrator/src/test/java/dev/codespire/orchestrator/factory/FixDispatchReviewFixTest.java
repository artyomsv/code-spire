package dev.codespire.orchestrator.factory;

import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.work.WorkReviewFixRows;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A person's {@code /fix} while the factory's review fix loop owns the pull request (artyomsv/code-spire#623): refused
 * before anything is counted or queued, and a run recorded in the moment the loop claimed the pull request is withdrawn.
 */
class FixDispatchReviewFixTest {

    private static final String REVIEW = "review::TEST-ws/TEST-repo#1";
    private final List<String> asked = new ArrayList<>();
    private boolean owned;

    private FixDispatch dispatch() {
        FixDispatch dispatch = new FixDispatch();
        // The real one reads the database; this plain unit test answers what the test set, and records what was asked.
        dispatch.reviewFixes = new WorkReviewFixRows() {
            @Override public boolean fixing(String reviewId) { asked.add("fixing:" + reviewId); return owned; }
            @Override public boolean fixingUnderLock(String reviewId) { asked.add("locked:" + reviewId); return owned; }
        };
        return dispatch;
    }

    /** The other collaborators are null: a refusal that reached the caps or the target would throw. */
    @Test
    void refusesWhileTheFactoryFixesThePullRequestItself() {
        owned = true;

        FixDispatch.Refused refused = assertInstanceOf(FixDispatch.Refused.class,
                dispatch().plan(REVIEW, "TEST-thread", new RepoRef("TEST-ws", "TEST-repo")));

        assertTrue(refused.why().contains("the factory is fixing this pull request"), refused.why());
        assertEquals(List.of("fixing:" + REVIEW), asked);
    }

    /** Asked again after the run is recorded, under the loop's lock: never the unlocked read. */
    @Test
    void theSecondLookTakesTheLock() {
        owned = true;
        assertTrue(dispatch().ownedByFactory(REVIEW));
        owned = false;
        assertFalse(dispatch().ownedByFactory(REVIEW));
        assertEquals(List.of("locked:" + REVIEW, "locked:" + REVIEW), asked);
    }

    /** A withdrawn run is marked failed, never launched, and the author is told why. */
    @Test
    void aWithdrawnRunIsMarkedFailed() {
        List<String> failed = new ArrayList<>();
        FactoryRunProjection runs = new FactoryRunProjection() {
            @Override public void dispatchFailed(String runId, String detail) { failed.add(runId + "|" + detail); }
        };

        String why = dispatch().withdrawn(runs, "TEST-run");

        assertEquals(FixDispatch.FACTORY_FIXING, why);
        assertEquals(List.of("TEST-run|" + FixDispatch.FACTORY_FIXING), failed);
    }
}
