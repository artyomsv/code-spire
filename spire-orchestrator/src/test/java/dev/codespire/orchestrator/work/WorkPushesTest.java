package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPolicy;
import dev.codespire.contract.work.WorkPolicyLimits;
import dev.codespire.contract.work.WorkProgress;
import dev.codespire.contract.work.WorkRunBinding;
import dev.codespire.contract.work.WorkSteps;
import dev.codespire.orchestrator.work.WorkPushes.Push;
import dev.codespire.worksource.WorkIssueLocation;
import dev.codespire.worksource.WorkIssueRef;
import dev.codespire.worksource.WorkSourceType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The facts that say a push arrived, one by one. {@link WorkPushesIT} has the histories of the production flow. */
class WorkPushesTest {
    private static final PullRequestRef PR = new PullRequestRef(901, "https://forge.example.test/TEST/901", false);
    private static final WorkIssueLocation ISSUE = new WorkIssueLocation(new WorkIssueRef(WorkSourceType.GITHUB,
            "https://tracker.example.test", "TEST-project", "TEST-issue"), "TEST-42", URI.create("https://tracker.example.test/TEST-42"));

    private static final String BUILT = "a".repeat(40);
    private static final String REPAIRED = "b".repeat(40);
    private static final String REFUSED = "c".repeat(40);
    private static final String OF_A_PERSON = "d".repeat(40);

    /** What happened, and in which phase. */
    private record Step(String phase, String milestone) {
    }

    /** The run whose execution the item holds, and its pull request. */
    private record Held(String run, String head, PullRequestRef pullRequest) {
    }

    private static final Step DELIVERY_STARTED = new Step("deliver", "PHASE_STARTED");
    private static final Step DELIVERED = new Step("deliver", "PHASE_COMPLETED");
    private static final Step REPAIR_ASKED = new Step("build", "REVIEW_FIX_REQUESTED");
    private static final Step HANDED = new Step("review", "REVIEW_FIX_HANDED");
    private static final Held BUILD = new Held("TEST-build", BUILT, PR);
    private static final Held REPAIR = new Held("TEST-repair", REPAIRED, PR);
    /** Continue at review keeps the run and takes the commit of the person. */
    private static final Held PERSONS_COMMIT = new Held("TEST-repair", OF_A_PERSON, PR);

    private static WorkItemEvent fact(long generation, Step step, Held held) {
        WorkPolicyLimits limits = new WorkPolicyLimits(60, 5, 20, 7200, 2_000_000, 40, Set.of());
        WorkPolicy.Selection selection = new WorkPolicy.Selection(null, Map.of(), List.of(), "TEST-policy", List.of(), null, limits);
        WorkExecution execution = new WorkExecution(held.run(), new WorkRunBinding("TEST-item", generation, UUID.randomUUID(), "a".repeat(64)),
                held.head(), null, null, held.pullRequest(), null);
        return new WorkItemEvent("TEST-item", UUID.randomUUID(), UUID.randomUUID(), ISSUE, generation, 1, null, Map.of(),
                new WorkItemEvent.Authority(UUID.randomUUID(), 1, 1, 1), selection, step.phase(), "active", "TEST-reason", limits, step.milestone(), null,
                WorkProgress.empty().withExecution(execution));
    }

    private static List<String> headsOf(WorkItemEvent... facts) {
        return pushesOf(facts).stream().map(Push::head).toList();
    }

    private static List<Push> pushesOf(WorkItemEvent... facts) {
        List<EventEnvelope> events = IntStream.range(0, facts.length).mapToObj(index -> new EventEnvelope(UUID.randomUUID(), "TEST", 1, "TEST-item",
                index + 1, Instant.EPOCH, "TEST-item", null, "system", (Object) facts[index])).toList();
        return WorkPushes.of(events);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PUBLICATION_LINKED", "PUBLICATION_OBSERVED"})
    void anObservedDeliveryIsAPush(String milestone) {
        assertEquals(List.of(BUILT), headsOf(fact(1, new Step("deliver", milestone), BUILD)));
    }

    /** The page of a viewer has the number too: the steps themselves are for an administrator. */
    @Test
    void aBuildSaysHowManyPlanStepsItHolds() {
        WorkItemEvent built = fact(1, DELIVERED, BUILD);
        WorkSteps steps = WorkSteps.of(3).completedWith(new WorkSteps.StepResult(0, built.progress().execution(), true, false));
        assertEquals(1, pushesOf(built.stepped(steps)).getFirst().planSteps());
        assertNull(pushesOf(built).getFirst().planSteps());
    }

    @Test
    void aPushThatIsToldTwiceIsListedOnce() {
        assertEquals(List.of(BUILT), headsOf(fact(1, new Step("deliver", "PUBLICATION_LINKED"), BUILD),
                fact(1, new Step("deliver", "PUBLICATION_OBSERVED"), BUILD)));
    }

    @Test
    void aHandOffThatKeptTheDeliveredRepairIsAPush() {
        assertEquals(List.of(BUILT, REPAIRED), headsOf(fact(1, DELIVERED, BUILD), fact(1, REPAIR_ASKED, BUILD),
                fact(1, DELIVERY_STARTED, REPAIR), fact(1, HANDED, REPAIR)));
    }

    @Test
    void aHandOffOnAReviewedCommitIsNoPush() {
        assertEquals(List.of(), headsOf(fact(1, REPAIR_ASKED, PERSONS_COMMIT), fact(1, HANDED, PERSONS_COMMIT)), "nothing went to delivery");
        assertEquals(List.of(), headsOf(fact(1, REPAIR_ASKED, PERSONS_COMMIT), fact(1, DELIVERY_STARTED, new Held("TEST-second", REFUSED, PR)),
                fact(1, HANDED, PERSONS_COMMIT)), "the push of the repair was refused");
        assertEquals(List.of(), headsOf(fact(1, DELIVERY_STARTED, BUILD), fact(1, REPAIR_ASKED, BUILD), fact(1, HANDED, BUILD)),
                "that delivery was before the repair");
    }

    @Test
    void aPersonsCommitAfterARepairIsNoPush() {
        assertEquals(List.of(BUILT, REPAIRED), headsOf(fact(1, DELIVERED, BUILD), fact(1, REPAIR_ASKED, BUILD), fact(1, DELIVERED, REPAIR),
                fact(1, new Step("review", "OPERATOR_RESUMED"), PERSONS_COMMIT), fact(1, HANDED, PERSONS_COMMIT)));
    }

    @Test
    void anEarlierAttemptIsNotListed() {
        assertEquals(List.of(REPAIRED), headsOf(fact(1, DELIVERED, BUILD), fact(2, DELIVERED, REPAIR)));
    }

    @ParameterizedTest
    @CsvSource({"deliver,PHASE_STARTED", "deliver,PULL_REQUEST_CLOSED", "deliver,WORK_ITEM_STOPPED", "verify,PHASE_COMPLETED"})
    void aPullRequestThatIsOnlyKeptIsNoPush(String phase, String milestone) {
        assertEquals(List.of(), headsOf(fact(1, new Step(phase, milestone), BUILD)));
    }
}
