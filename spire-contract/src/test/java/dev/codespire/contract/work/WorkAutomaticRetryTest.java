package dev.codespire.contract.work;

import static org.junit.jupiter.api.Assertions.*;

import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.contract.work.WorkAutomaticRetry.Change;
import dev.codespire.contract.work.WorkAutomaticRetry.Ended;
import dev.codespire.contract.work.WorkAutomaticRetry.Kind;
import dev.codespire.worksource.WorkIssueLocation;
import dev.codespire.worksource.WorkIssueRef;
import dev.codespire.worksource.WorkSourceType;
import java.net.URI;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What a waiting work item may start by itself (artyomsv/code-spire#754). */
class WorkAutomaticRetryTest {
    private static final String HEAD = "b".repeat(40);
    private static final String OTHER_HEAD = "c".repeat(40);
    private static final Set<Kind> BOTH = Set.of(Kind.REPAIR, Kind.CONTINUE);
    private static final Ended BY_ITSELF = new Ended(null, false, false);
    private static final Ended CANCELLED = new Ended(null, true, false);
    private static final Ended PUSH_FAILED = new Ended("publication_failed", false, false);

    private static WorkItemEvent handedAtReview(String reason) {
        return WorkReviewFixLifecycle.handed(atReview(HEAD), reason, execution(HEAD));
    }

    private static WorkItemEvent handedAtLand(String reason) {
        return WorkItemLifecycle.landHanded(atReview(HEAD), reason);
    }

    private static WorkExecution execution(String head) {
        return new WorkExecution("TEST-run", new WorkRunBinding("TEST-item", 1, UUID.randomUUID(), "a".repeat(64)), head, null, null,
                new PullRequestRef(42, "https://forge.example.test/TEST/42", false), null);
    }

    /** An item delivered at {@code head}, whose review has started. */
    private static WorkItemEvent atReview(String head) {
        Map<WorkPolicy.Phase, String> modes = new EnumMap<>(WorkPolicy.Phase.class);
        for (WorkPolicy.Phase phase : WorkPolicy.Phase.values()) modes.put(phase, "auto");
        modes.put(WorkPolicy.Phase.DELIVER, "pr");
        modes.put(WorkPolicy.Phase.LAND, "approve");
        WorkPolicy.Profile profile = new WorkPolicy.Profile(UUID.randomUUID(), "TEST-policy", 1, 1, modes,
                new WorkPolicyLimits(60, 5, 20, 7200, 2_000_000, 40, Set.of()));
        WorkPolicy.Selection selection = new WorkPolicy.Selection(profile, profile.modes(), List.of(), "policy_selected", List.of(),
                profile, profile.limits());
        WorkIssueLocation issue = new WorkIssueLocation(new WorkIssueRef(WorkSourceType.GITHUB, "https://tracker.example.test",
                "TEST-project", "TEST-issue"), "TEST-42", URI.create("https://tracker.example.test/TEST-42"));
        WorkItemEvent item = new WorkItemEvent("TEST-item", UUID.randomUUID(), UUID.randomUUID(), issue, 1, 1, profile, profile.modes(),
                new WorkItemEvent.Authority(UUID.randomUUID(), 1, 1, 1), selection, "review", "active", "phase_started");
        WorkProgress progress = WorkProgress.empty().start(UUID.randomUUID(), "build", Instant.EPOCH).finish(0, 0, 0)
                .start(UUID.randomUUID(), "review", Instant.EPOCH).withExecution(execution(head));
        return item.decision(1, item.authority(), selection, "review", "active", "phase_started", "PHASE_STARTED", null, progress);
    }

    @Test void everyHandOffReasonIsDecided() {
        assertFalse(WorkReviewFixLifecycle.REVIEW_FIX_HANDOFF_REASONS.isEmpty());
        assertFalse(WorkItemLifecycle.LAND_HANDOFF_REASONS.isEmpty());
        for (String reason : WorkReviewFixLifecycle.REVIEW_FIX_HANDOFF_REASONS) assertTrue(WorkAutomaticRetry.decided(reason), reason);
        for (String reason : WorkItemLifecycle.LAND_HANDOFF_REASONS) assertTrue(WorkAutomaticRetry.decided(reason), reason);
    }

    @ParameterizedTest
    @ValueSource(strings = {"review_fix_checks_left", "review_fix_checks_unreported", "review_fix_checks_insufficient",
            "review_fix_checks_unlocated", "review_fix_checks_external", "review_fix_checks_rerun_refused", "review_fix_checks_not_restarted", "review_fix_conflict_left", "review_fix_conflict_run_failed", "review_fix_merge_missing",
            "review_fix_already_made", "review_fix_conflict_already_tried"})
    void aRepairThatDidNotAnswerMayBeTriedAgain(String reason) {
        assertEquals(BOTH, WorkAutomaticRetry.allowed(handedAtReview(reason), BY_ITSELF));
    }

    @Test void aFindingTheFixerLeftWaitsForItsReviewOnly() {
        assertEquals(Set.of(Kind.CONTINUE), WorkAutomaticRetry.allowed(handedAtReview("review_fix_findings_left"), BY_ITSELF));
    }

    @ParameterizedTest
    @ValueSource(strings = {"review_fix_protected_paths", "review_fix_item_limit_reached", "review_fix_conflict_limit_reached",
            "review_fix_head_moved", "review_fix_manual_fix_pushed", "review_fix_forge_refused", "review_fix_publication_failed"})
    void aPersonDecidesTheseAtReview(String reason) {
        assertEquals(Set.of(), WorkAutomaticRetry.allowed(handedAtReview(reason), PUSH_FAILED));
    }

    @Test void landTriesAgainOnlyAfterItsOwnFix() {
        Set<String> afterAFix = Set.of("land_fix_run_failed", "land_fix_stopped");
        for (String reason : WorkItemLifecycle.LAND_HANDOFF_REASONS)
            assertEquals(afterAFix.contains(reason) ? BOTH : Set.of(), WorkAutomaticRetry.allowed(handedAtLand(reason), PUSH_FAILED), reason);
    }

    /** The run may not say whether it pushed: the pull request still has the head, and that decides. */
    @Test void aStopIsAllowedOnlyForAFailedPublication() {
        for (WorkItemEvent stopped : List.of(handedAtReview("review_fix_stopped"), handedAtLand("land_fix_stopped"))) {
            assertEquals(BOTH, WorkAutomaticRetry.allowed(stopped, PUSH_FAILED), stopped.reason());
            assertEquals(Set.of(), WorkAutomaticRetry.allowed(stopped, new Ended("publication_failed", false, true)), "a push that is not there");
            assertEquals(Set.of(), WorkAutomaticRetry.allowed(stopped, new Ended("publication_failed", true, false)), "a person's cancel");
        }
    }

    @ParameterizedTest @NullSource
    @ValueSource(strings = {"gate_rejected", "verify_stopped_by_operator", "gate_expired", "publication_permit_expired", "TEST-other"})
    void anyOtherStopWaitsForAPerson(String note) {
        Ended ended = new Ended(note, false, false);
        assertEquals(Set.of(), WorkAutomaticRetry.allowed(handedAtReview("review_fix_stopped"), ended));
        assertEquals(Set.of(), WorkAutomaticRetry.allowed(handedAtLand("land_fix_stopped"), ended));
    }

    @Test void aRunAPersonCancelledIsNotAllowed() {
        for (WorkItemEvent failed : List.of(handedAtReview("review_fix_run_failed"), handedAtReview("review_fix_conflict_run_failed"),
                handedAtLand("land_fix_run_failed"))) {
            assertEquals(BOTH, WorkAutomaticRetry.allowed(failed, BY_ITSELF), failed.reason());
            assertEquals(Set.of(), WorkAutomaticRetry.allowed(failed, CANCELLED), failed.reason());
        }
    }

    @Test void blockersThatHadTheirRoundWaitForAConflictOnly() {
        WorkItemEvent item = atReview(HEAD);
        WorkItemEvent waiting = WorkItemLifecycle.state(item, "active", "review_blockers_open", "REVIEW_WAITING", null, item.progress());
        assertEquals(Set.of(Kind.REPAIR), WorkAutomaticRetry.allowed(waiting, CANCELLED), "a person asked for the review after the cancel");
        assertEquals(Set.of(), WorkAutomaticRetry.allowed(item, BY_ITSELF), "a review under way");
    }

    @ParameterizedTest @ValueSource(strings = {"suspended", "stopped"})
    void anItemThatWaitsForNoFixStartsNothing(String status) {
        WorkItemEvent handed = handedAtReview("review_fix_checks_left");
        WorkItemEvent held = WorkItemLifecycle.state(handed, status, handed.reason(), handed.milestone(), null, handed.progress());
        assertEquals(Set.of(), WorkAutomaticRetry.allowed(held, BY_ITSELF));
    }

    @Test void anOpenGateOrUnknownUsageStartsNothing() {
        WorkItemEvent handed = handedAtReview("review_fix_checks_left");
        WorkGate gate = new WorkGate(UUID.randomUUID(), 1, "OPEN", "land", 1, 5, 1, handed.authority(), HEAD, Instant.EPOCH,
                Instant.EPOCH.plusSeconds(60), null, null, null, null);
        assertEquals(Set.of(), WorkAutomaticRetry.allowed(WorkItemLifecycle.state(handed, handed.workflowStatus(), handed.reason(),
                handed.milestone(), gate, handed.progress()), BY_ITSELF));
        assertEquals(Set.of(), WorkAutomaticRetry.allowed(WorkItemLifecycle.state(handed, handed.workflowStatus(), handed.reason(),
                handed.milestone(), null, handed.progress().unknownUsage()), BY_ITSELF));
    }

    @Test void onlyTheUnansweredGateForTheReviewedHeadCanBeWithdrawn() {
        WorkItemEvent item = atReview(HEAD);
        WorkProgress reviewed = item.progress().finish(0, 0, 0).withExecution(execution(HEAD).reviewed("TEST-review"));
        WorkItemEvent land = item.decision(1, item.authority(), item.policy(), "land", "awaiting_input",
                "phase_completed", "PHASE_COMPLETED", null, reviewed);
        WorkItemEvent gate = WorkGateOpenings.approvalGate(land, land, new WorkItemLifecycle.GateOpening(4, Instant.EPOCH, UUID.randomUUID()));
        assertEquals(Set.of(Kind.REPAIR), WorkAutomaticRetry.allowed(gate, BY_ITSELF));
        assertEquals(Set.of(), WorkAutomaticRetry.allowed(gate, CANCELLED));
        assertFalse(WorkAutomaticRetry.landGate(WorkItemLifecycle.state(gate, gate.workflowStatus(), gate.reason(),
                gate.milestone(), gate.gate(), reviewed.withExecution(execution(OTHER_HEAD).reviewed("TEST-review")))));
        WorkItemEvent mark = WorkAutomaticRetry.marked(gate, Change.LAND_STATUS);
        assertEquals(gate.gate().id(), mark.gate().id());
        assertEquals("SUPERSEDED", mark.gate().state());
        assertEquals(gate.gate().version() + 1, mark.gate().version());
        assertFalse(mark.progress().reserved());
    }

    @Test void aMarkCountsForItsHeadGenerationAndKindOnly() {
        WorkItemEvent handed = handedAtReview("review_fix_checks_left");
        WorkItemEvent mark = WorkAutomaticRetry.marked(handed, Change.NEW_CONFLICT);
        assertEquals(mark, WorkAutomaticRetry.used(List.of(handed, mark, handed), HEAD, Kind.REPAIR).orElseThrow());
        assertTrue(WorkAutomaticRetry.used(List.of(handed, mark), HEAD, Kind.CONTINUE).isEmpty(), "another kind");
        assertTrue(WorkAutomaticRetry.used(List.of(handed, mark), OTHER_HEAD, Kind.REPAIR).isEmpty(), "another head");
        WorkItemEvent readmitted = mark.readmit();
        assertTrue(WorkAutomaticRetry.used(List.of(handed, mark, readmitted), HEAD, Kind.REPAIR).isEmpty(), "another generation");
        assertTrue(WorkAutomaticRetry.used(List.of(handed), HEAD, Kind.REPAIR).isEmpty(), "no mark");
    }

    @ParameterizedTest @EnumSource(Change.class)
    void aMarkNamesTheChangeAndKeepsTheHead(Change change) {
        WorkItemEvent mark = WorkAutomaticRetry.marked(handedAtLand("land_fix_run_failed"), change);
        assertEquals("AUTOMATIC_RETRY", mark.milestone());
        assertEquals(change.reason(), mark.reason());
        assertEquals(change == Change.LAND_CLEAR ? "land" : "review", mark.phase());
        assertEquals(HEAD, mark.progress().execution().head());
        assertTrue(WorkAutomaticRetry.used(List.of(mark), HEAD, change.kind()).isPresent());
    }
}
