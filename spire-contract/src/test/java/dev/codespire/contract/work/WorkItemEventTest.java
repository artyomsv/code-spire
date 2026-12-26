package dev.codespire.contract.work;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.worksource.WorkIssueLocation;
import dev.codespire.worksource.WorkIssueRef;
import dev.codespire.worksource.WorkSourceType;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** A component on the work event survives every wither (CLAUDE.md: a wire record's rebuild sites drop it silently). */
class WorkItemEventTest {
    static WorkItemEvent item() {
        return item(new WorkPolicyLimits(60, 5, 20, 7200, 2_000_000, 40, Set.of()));
    }

    static WorkItemEvent item(WorkPolicyLimits limits) {
        Map<WorkPolicy.Phase, String> modes = Map.of(WorkPolicy.Phase.INTAKE, "auto", WorkPolicy.Phase.SPEC, "auto");
        WorkPolicy.Profile profile = new WorkPolicy.Profile(UUID.randomUUID(), "TEST-policy", 1, 1, modes, limits);
        WorkPolicy.Selection selection = new WorkPolicy.Selection(profile, profile.modes(), List.of(), "policy_selected", List.of(), profile, profile.limits());
        WorkIssueLocation issue = new WorkIssueLocation(new WorkIssueRef(WorkSourceType.GITHUB, "https://tracker.example.test", "TEST-project",
                "TEST-issue"), "TEST-42", URI.create("https://tracker.example.test/TEST-42"));
        return new WorkItemEvent("TEST-item", UUID.randomUUID(), UUID.randomUUID(), issue, 1, 1, profile, profile.modes(),
                new WorkItemEvent.Authority(UUID.randomUUID(), 1, 1, 1), selection, "spec", "awaiting_input", "specification_to_write");
    }

    @Test
    void legacyAuthorityRequiresTheSameSourceRevisionToEstablishPermissions() throws Exception {
        UUID account = UUID.randomUUID();
        ObjectMapper mapper = new ObjectMapper();
        var old = mapper.readValue("""
                {"accountId":"%s","sourceRevision":2,"accountRevision":1,"repositoryRevision":1}
                """.formatted(account), WorkItemEvent.Authority.class);
        assertEquals(new WorkItemEvent.Authority(account, 2, 1, 1), old);
        assertTrue(old.sameDecisionAuthority(new WorkItemEvent.Authority(account, 2, 3, 4, "TEST-digest")));
        assertFalse(old.sameDecisionAuthority(new WorkItemEvent.Authority(account, 3, 1, 1, "TEST-digest")));
        assertFalse(old.sameDecisionAuthority(new WorkItemEvent.Authority(UUID.randomUUID(), 2, 1, 1)));
    }

    @Test
    void everyWitherCarriesTheDraft() {
        WorkDraft draft = WorkDraft.admitted();
        WorkItemEvent drafted = item().drafted(draft);

        assertEquals(draft, drafted.withMilestone("TEST-MILESTONE").draft(), "withMilestone");
        assertEquals(draft, drafted.decision(2, drafted.authority(), drafted.policy(), "spec", "active", "phase_started",
                "PHASE_STARTED", null, drafted.progress()).draft(), "decision");
        assertEquals(draft, drafted.readmit().draft(), "readmit");
        assertEquals(draft, drafted.controlled(null).draft(), "controlled");
        assertEquals(draft, drafted.prepared(null).draft(), "prepared");
    }

    @Test
    void everyWitherCarriesTheSteps() {
        WorkSteps steps = WorkSteps.of(3);
        WorkItemEvent stepped = item().stepped(steps);

        assertEquals(steps, stepped.withMilestone("TEST-MILESTONE").steps(), "withMilestone");
        assertEquals(steps, stepped.decision(2, stepped.authority(), stepped.policy(), "build", "active", "phase_started",
                "PHASE_STARTED", null, stepped.progress()).steps(), "decision");
        assertEquals(steps, stepped.controlled(null).steps(), "controlled");
        assertEquals(steps, stepped.prepared(null).steps(), "prepared");
        assertEquals(steps, stepped.drafted(WorkDraft.admitted()).steps(), "drafted");
    }

    static WorkLimitRaise raise(long extraRuns) {
        return raise(extraRuns, 0);
    }

    static WorkLimitRaise raise(long extraRuns, long extraRepairs) {
        return new WorkLimitRaise(extraRuns, false, new WorkLimitRaise.Numbers(60, 15, 20, 7200, 2_000_000, 40, 15),
                new WorkLimitRaise.Numbers(60, 15 + extraRuns, 20, 7200, 2_000_000, 40, WorkLimitRaise.maxRepairs(extraRepairs)),
                "TEST-operator", "TEST-note", List.of(new WorkLimitRaise.ProfileRef("TEST-profile", 2)), extraRepairs);
    }

    /** {@code item} with these counts and nothing else changed. */
    static WorkItemEvent counted(WorkItemEvent item, long runs, long steps, long repairs) {
        WorkProgress p = item.progress();
        return withProgress(item, new WorkProgress(p.attemptId(), p.attemptPhase(), p.attemptState(), p.reserved(), p.startedAt(), runs, steps,
                p.wallSeconds(), p.costMillicents(), p.calls(), p.usageUnknown(), p.execution(), repairs));
    }

    private static WorkItemEvent withProgress(WorkItemEvent item, WorkProgress progress) {
        return WorkItemLifecycle.state(item, item.workflowStatus(), item.reason(), item.milestone(), item.gate(), progress);
    }

    @Test
    void theRepairsEndAtTheirOwnLimitUntilMoreAreGranted() {
        WorkItemEvent last = counted(item(), 0, 0, 14);
        assertNull(last.repairLimitReached());
        assertEquals(1, last.repairsLeft());

        WorkItemEvent full = counted(item(), 0, 0, 15);
        assertEquals("maxRepairsPerItem", full.repairLimitReached());
        assertEquals(0, full.repairsLeft());
        assertEquals("maxRepairsPerItem", full.raised(raise(5), full.admittedLimits()).repairLimitReached(), "builds of the plan are no repairs");

        WorkItemEvent granted = full.raised(raise(0, 5), full.admittedLimits());
        assertNull(granted.repairLimitReached());
        assertEquals(20, granted.maxRepairs());
        assertEquals(5, granted.repairsLeft());
        assertEquals(0, counted(granted, 0, 0, 21).repairsLeft(), "never negative");
    }

    /** An operator uses a maximum of 0 builds as the brake, so it is named before the repairs. */
    @Test
    void aMaximumOfNoBuildsStopsEveryRepair() {
        WorkItemEvent braked = item(new WorkPolicyLimits(60, 0, 20, 7200, 2_000_000, 40, Set.of()));

        for (WorkItemEvent item : List.of(braked, counted(braked, 0, 0, 15), braked.raised(raise(0, 5), braked.admittedLimits()))) {
            assertEquals("maxRunsPerItem", item.repairLimitReached());
            assertEquals(0, item.repairsLeft());
        }
    }

    @Test
    void thePlanLeavesTheRepairsFree() {
        WorkItemEvent built = counted(item(), 5, 20, 0);

        assertEquals("maxRunsPerItem", built.progress().limitReached(built.policy().limits(), "build"));
        assertNull(built.repairLimitReached());
        assertEquals(15, built.repairsLeft());
    }

    @Test
    void timeCostAndCallsStopARepairToo() {
        WorkItemEvent item = item();
        assertEquals("maxWallClockSeconds", withProgress(item, item.progress().finish(7200, 0, 0)).repairLimitReached());
        assertEquals("maxCostMillicents", withProgress(item, item.progress().finish(0, 2_000_000, 0)).repairLimitReached());
        assertEquals("maxCallsPerItem", withProgress(item, item.progress().finish(0, 0, 40)).repairLimitReached());
        assertEquals("usage_unknown", withProgress(item, item.progress().unknownUsage()).repairLimitReached());
    }

    @Test
    void theLargestGrantOfRepairsDoesNotOverflow() {
        WorkItemEvent granted = counted(item(), 0, 0, 3).raised(raise(0, Long.MAX_VALUE), item().admittedLimits());

        assertEquals(Long.MAX_VALUE, granted.maxRepairs());
        assertEquals(Long.MAX_VALUE - 3, granted.repairsLeft());
        assertNull(granted.repairLimitReached());
    }

    @Test
    void readmissionKeepsTheRepairsAndTheirGrant() {
        WorkItemEvent once = counted(item().raised(raise(0, 5), item().admittedLimits()), 0, 0, 18).readmit();

        for (WorkItemEvent readmitted : List.of(once, once.readmit())) {
            assertEquals(18, readmitted.progress().repairs());
            assertEquals(20, readmitted.maxRepairs());
            assertEquals(2, readmitted.repairsLeft());
        }
    }

    /** The repairs of an older event are in its runs (artyomsv/code-spire#767), so its item gets all 15 in addition. */
    @Test
    void anOlderEventWithoutRepairsReadsAsNone() throws Exception {
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        WorkItemEvent item = counted(item().raised(raise(5, 4), item().admittedLimits()), 3, 1, 2);
        com.fasterxml.jackson.databind.node.ObjectNode json = mapper.valueToTree(item);
        assertNotNull(((com.fasterxml.jackson.databind.node.ObjectNode) json.get("progress")).remove("repairs"));
        assertNotNull(((com.fasterxml.jackson.databind.node.ObjectNode) json.get("raise")).remove("extraRepairs"));

        WorkItemEvent replayed = mapper.treeToValue(json, WorkItemEvent.class);

        assertEquals(counted(item, 3, 1, 0).progress(), replayed.progress());
        assertEquals(5, replayed.extraRuns());
        assertEquals(15, replayed.maxRepairs());
        assertEquals(15, replayed.repairsLeft());
    }

    @Test
    void everyWitherCarriesTheRaise() {
        WorkLimitRaise raise = raise(5);
        WorkItemEvent before = item();
        WorkItemEvent raised = before.raised(raise, before.admittedLimits());

        assertEquals(raise, raised.raise());
        assertEquals("LIMITS_RAISED", raised.milestone());
        assertEquals(before.reason(), raised.reason(), "the raise itself moves nothing");
        assertEquals(raise, raised.withMilestone("TEST-MILESTONE").raise(), "withMilestone");
        assertEquals(raise, raised.decision(2, raised.authority(), raised.policy(), "spec", "active", "phase_started",
                "PHASE_STARTED", null, raised.progress()).raise(), "decision");
        assertEquals(raise, raised.readmit().raise(), "readmit");
        assertEquals(raise, raised.controlled(null).raise(), "controlled");
        assertEquals(raise, raised.prepared(null).raise(), "prepared");
        assertEquals(raise, raised.drafted(WorkDraft.admitted()).raise(), "drafted");
        assertEquals(raise, raised.stepped(WorkSteps.of(3)).raise(), "stepped");
    }

    /** An item that keeps no place is rebuilt from the policy, not copied. */
    @Test
    void reconcileCarriesTheRaise() {
        WorkPolicyLimits pinned = new WorkPolicyLimits(60, 15, 20, 7200, 2_000_000, 40, Set.of());
        WorkControl control = new WorkControl(null, null, null, null, null, null, null, null, "TEST-tracker-id");
        WorkItemEvent raised = item().controlled(control).raised(raise(5), pinned);

        WorkItemEvent next = WorkItemLifecycle.reconcile(raised.workItemId(), raised.sourceId(), raised.repositoryId(), raised.issue(),
                2, raised.authority(), raised.policy(), raised);

        assertEquals("specification_required", next.reason(), "rebuilt");
        assertEquals(raise(5), next.raise());
        assertEquals(pinned, next.admittedLimits());
        assertEquals(control, next.control());
    }

    @Test
    void anOlderEventWithoutARaiseStillReplays() throws Exception {
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        WorkItemEvent item = item();
        com.fasterxml.jackson.databind.node.ObjectNode json = mapper.valueToTree(item);
        assertNotNull(json.remove("raise"));
        assertNotNull(((com.fasterxml.jackson.databind.node.ObjectNode) json.get("policy")).remove("extraRuns"));

        WorkItemEvent replayed = mapper.treeToValue(json, WorkItemEvent.class);

        assertNull(replayed.raise());
        assertEquals(0, replayed.policy().extraRuns());
        assertEquals(item, replayed);
    }

    @Test
    void aRaiseSurvivesTheStoredEventRoundTrip() throws Exception {
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        WorkItemEvent raised = counted(item().raised(raise(5, 4), item().admittedLimits()), 3, 1, 2).readmit();
        assertEquals(5, raised.policy().extraRuns());
        assertEquals(19, raised.maxRepairs());
        assertEquals(2, raised.progress().repairs());
        assertEquals(raised, mapper.readValue(mapper.writeValueAsBytes(raised), WorkItemEvent.class));
    }

    @Test
    void aGrantCannotBeNegative() {
        assertThrows(IllegalArgumentException.class, () -> raise(-1));
        assertThrows(IllegalArgumentException.class, () -> raise(0, -1));
    }

    static final WorkPolicyLimits FIFTEEN_RUNS = new WorkPolicyLimits(60, 15, 20, 7200, 2_000_000, 40, Set.of());

    /** Used runs survive a new generation, so the grant must too, and only once. */
    @Test
    void readmissionKeepsTheGrantOnce() {
        WorkItemEvent once = item(FIFTEEN_RUNS).raised(raise(5), FIFTEEN_RUNS).readmit();
        WorkItemEvent twice = once.readmit();

        for (WorkItemEvent readmitted : List.of(once, twice)) {
            assertEquals(20, readmitted.policy().limits().maxRunsPerItem());
            assertEquals(FIFTEEN_RUNS, readmitted.admittedLimits());
        }
    }

    @Test
    void readmitFitsThePlanIntoTheGrantedRuns() {
        WorkDraft approved = approvedDraft();
        WorkItemEvent item = item(FIFTEEN_RUNS).drafted(approved).prepared(WorkDraftLifecycleTest.preparation(approved)).stepped(WorkSteps.of(5));
        WorkProgress used = new WorkProgress(null, null, null, false, null, 15, 0, 30, 500, 6);
        item = item.decision(1, item.authority(), item.policy(), "build", "stopped", "TEST-stopped", "TEST", null, used);

        assertEquals(WorkDraft.admitted(), item.readmit().draft(), "no run is left without the grant");
        assertEquals(approved, item.raised(raise(5), FIFTEEN_RUNS).readmit().draft());
    }

    /** Decision 12: the next generation builds the plan again from step 1, with its step count back at 0. */
    @Test
    void readmitResetsTheCursorAndTheStepCount() {
        WorkSteps two = WorkSteps.of(3).completedWith(WorkStepsTest.step(0, "TEST-run-1", "b".repeat(40)))
                .completedWith(WorkStepsTest.step(1, "TEST-run-2", "c".repeat(40)));
        WorkItemEvent built = item();
        WorkProgress used = new WorkProgress(null, null, null, false, null, 4, 2, 30, 500, 6, false, null, 3);
        built = built.decision(1, built.authority(), built.policy(), "build", "stopped", "TEST-stopped", "TEST", null, used).stepped(two);

        WorkItemEvent readmitted = built.readmit();

        assertEquals(new WorkSteps(3, 0, List.of(), Set.of()), readmitted.steps());
        assertEquals(0, readmitted.progress().steps());
        assertEquals(4, readmitted.progress().runs(), "runs survive a generation change");
        assertEquals(3, readmitted.progress().repairs(), "repairs survive a generation change");
        assertEquals(500, readmitted.progress().costMillicents(), "spend survives a generation change");
    }

    static WorkDraft approvedDraft() {
        return WorkDraft.admitted().withSpecification(new WorkDraft.Written(WorkDraftTest.stored('a'), "b".repeat(40), 1))
                .approved("spec").withPlan(WorkDraftTest.stored('c'), 1).approved("plan");
    }

    /** A7: an approved draft and the preparation registered from it travel on, so readmit spends nothing on them. */
    @Test
    void readmitKeepsAnApprovedDraft() {
        WorkDraft approved = approvedDraft();
        WorkPreparation preparation = WorkDraftLifecycleTest.preparation(approved);

        WorkItemEvent readmitted = item().drafted(approved).prepared(preparation).readmit();

        assertEquals(approved, readmitted.draft());
        assertEquals(preparation, readmitted.preparation());
    }

    /** Nothing approved is registered yet, so the next generation writes its specification again from an empty draft. */
    @Test
    void readmitDropsAnUnapprovedDraft() {
        WorkDraft specified = WorkDraft.admitted().withSpecification(new WorkDraft.Written(WorkDraftTest.stored('a'), "b".repeat(40), 1));

        assertEquals(WorkDraft.admitted(), item().drafted(specified).readmit().draft());
        assertEquals(WorkDraft.admitted(), item().drafted(approvedDraft()).readmit().draft(), "approved, but never registered");
    }

    /**
     * A hand-composed preparation beside an unwritten draft was never registered from it: readmit drops both, so the
     * next generation writes its specification instead of parking with a preparation no draft run can reach.
     */
    @Test
    void readmitDropsAPreparationNotRegisteredFromTheDraft() {
        WorkDraft approved = approvedDraft();
        WorkPreparation composed = new WorkPreparation(approved.specification(), approved.plan(), "main", "b".repeat(40), "codex",
                "TEST-model", "TEST-operator", WorkPreparation.VERIFY_BINDING, null, null, List.of("TEST-check"), 60);

        WorkItemEvent readmitted = item().drafted(WorkDraft.admitted()).prepared(composed).stepped(WorkSteps.of(2)).readmit();

        assertEquals(WorkDraft.admitted(), readmitted.draft());
        assertNull(readmitted.preparation());
        assertNull(readmitted.steps(), "no cursor outlives the plan it counted");
    }

    /**
     * A8: a reused plan must fit the step limit of the policy readmission selects now, or the item builds part of it and
     * stops at the cap; a plan longer than that limit is written again instead.
     */
    @Test
    void readmitWritesAgainAPlanLongerThanTheStepLimit() {
        WorkDraft approved = approvedDraft();
        // Runs enough for every step, so only the step limit decides.
        WorkItemEvent registered = item(new WorkPolicyLimits(60, 40, 20, 7200, 2_000_000, 40, Set.of())).drafted(approved)
                .prepared(WorkDraftLifecycleTest.preparation(approved));

        WorkItemEvent tooLong = registered.stepped(WorkSteps.of(21)).readmit();
        WorkItemEvent fits = registered.stepped(WorkSteps.of(20)).readmit();

        assertEquals(WorkDraft.admitted(), tooLong.draft());
        assertNull(tooLong.preparation());
        assertNull(tooLong.steps());
        assertEquals(approved, fits.draft(), "a plan of exactly the limit is reused");
        assertEquals(WorkSteps.of(20), fits.steps());
    }

    /**
     * A8, A11: every step builds in at least one run and runs survive readmission, so a reused plan must fit the runs the
     * item has left as well as the step limit; a 3-step plan with 2 of 5 runs left is written again.
     */
    @Test
    void readmitWritesAgainAPlanLongerThanTheRunsLeft() {
        WorkDraft approved = approvedDraft();
        WorkItemEvent registered = item().drafted(approved).prepared(WorkDraftLifecycleTest.preparation(approved));
        WorkProgress used = new WorkProgress(null, null, null, false, null, 3, 0, 30, 500, 6);
        registered = registered.decision(1, registered.authority(), registered.policy(), "build", "stopped", "TEST-stopped", "TEST", null, used);

        WorkItemEvent tooLong = registered.stepped(WorkSteps.of(3)).readmit();
        WorkItemEvent fits = registered.stepped(WorkSteps.of(2)).readmit();

        assertEquals(WorkDraft.admitted(), tooLong.draft());
        assertNull(tooLong.preparation());
        assertNull(tooLong.steps());
        assertEquals(approved, fits.draft(), "a plan of exactly the runs left is reused");
        assertEquals(WorkSteps.of(2), fits.steps());
    }

    @Test
    void stepsSurviveTheStoredEventRoundTrip() throws Exception {
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        WorkItemEvent stepped = item().stepped(WorkSteps.of(3).completedWith(WorkStepsTest.step(0, "TEST-run-1", "b".repeat(40))).lostCheckpoint("TEST-run-0"));
        assertEquals(stepped, mapper.readValue(mapper.writeValueAsBytes(stepped), WorkItemEvent.class));
    }

    @Test
    void aDraftSurvivesTheStoredEventRoundTrip() throws Exception {
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        WorkItemEvent drafted = item().drafted(WorkDraft.admitted());
        assertEquals(drafted, mapper.readValue(mapper.writeValueAsBytes(drafted), WorkItemEvent.class));
    }

    @Test
    void anOlderEventWithoutADraftStillReplays() throws Exception {
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        WorkItemEvent item = item();
        com.fasterxml.jackson.databind.node.ObjectNode json = mapper.valueToTree(item);
        json.remove("draft");
        json.remove("steps");
        assertEquals(item, mapper.treeToValue(json, WorkItemEvent.class));
    }
}
