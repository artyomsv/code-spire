package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPolicy;
import dev.codespire.contract.work.WorkPolicyLimits;
import dev.codespire.contract.work.WorkProgress;
import dev.codespire.contract.work.WorkRunBinding;
import dev.codespire.orchestrator.work.WorkPushes.Push;
import dev.codespire.worksource.WorkIssueLocation;
import dev.codespire.worksource.WorkIssueRef;
import dev.codespire.worksource.WorkSourceType;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The facts that say a push arrived, one by one. {@link WorkPushesIT} has the histories of the production flow. */
class WorkPushesTest {
    private static final PullRequestRef PR = new PullRequestRef(901, "https://forge.example.test/TEST/901", false);
    private static final WorkIssueLocation ISSUE = new WorkIssueLocation(new WorkIssueRef(WorkSourceType.GITHUB,
            "https://tracker.example.test", "TEST-project", "TEST-issue"), "TEST-42", URI.create("https://tracker.example.test/TEST-42"));

    private static WorkItemEvent fact(long generation, String phase, String milestone, String run, PullRequestRef pullRequest) {
        WorkPolicyLimits limits = new WorkPolicyLimits(60, 5, 20, 7200, 2_000_000, 40, Set.of());
        WorkPolicy.Selection selection = new WorkPolicy.Selection(null, Map.of(), List.of(), "TEST-policy", List.of(), null, limits);
        WorkExecution execution = new WorkExecution(run, new WorkRunBinding("TEST-item", generation, UUID.randomUUID(), "a".repeat(64)),
                headOf(run), null, null, pullRequest, null);
        return new WorkItemEvent("TEST-item", UUID.randomUUID(), UUID.randomUUID(), ISSUE, generation, 1, null, Map.of(),
                new WorkItemEvent.Authority(UUID.randomUUID(), 1, 1, 1), selection, phase, "active", "TEST-reason", limits, milestone, null,
                WorkProgress.empty().withExecution(execution));
    }

    private static String headOf(String run) {
        return run.substring(run.length() - 1).repeat(40);
    }

    private static List<String> runsOf(WorkItemEvent... facts) {
        List<EventEnvelope> events = IntStream.range(0, facts.length).mapToObj(index -> new EventEnvelope(UUID.randomUUID(), "TEST", 1, "TEST-item",
                index + 1, Instant.EPOCH, "TEST-item", null, "system", (Object) facts[index])).toList();
        return WorkPushes.of(events).stream().map(Push::runId).toList();
    }

    @Test
    void anObservedDeliveryIsOnePush() {
        assertEquals(List.of("TEST-a"), runsOf(fact(1, "deliver", "PHASE_STARTED", "TEST-a", null),
                fact(1, "deliver", "PUBLICATION_LINKED", "TEST-a", PR), fact(1, "deliver", "PUBLICATION_OBSERVED", "TEST-a", PR)));
    }

    @Test
    void aHandOffIsAPushOnlyWhenItKeptTheExecutionOfTheRepair() {
        WorkItemEvent delivered = fact(1, "deliver", "PHASE_COMPLETED", "TEST-a", PR);
        WorkItemEvent request = fact(1, "build", "REVIEW_FIX_REQUESTED", "TEST-a", PR);
        assertEquals(List.of("TEST-a", "TEST-b"), runsOf(delivered, request, fact(1, "review", "REVIEW_FIX_HANDED", "TEST-b", PR)));
        assertEquals(List.of("TEST-a"), runsOf(delivered, request, fact(1, "review", "REVIEW_FIX_HANDED", "TEST-a", PR)));
    }

    @Test
    void anEarlierAttemptIsNotListed() {
        assertEquals(List.of("TEST-b"), runsOf(fact(1, "deliver", "PHASE_COMPLETED", "TEST-a", PR), fact(2, "deliver", "PHASE_COMPLETED", "TEST-b", PR)));
    }

    @Test
    void aPullRequestThatIsOnlyKeptIsNoPush() {
        Stream.of("PHASE_STARTED", "PULL_REQUEST_CLOSED", "WORK_ITEM_STOPPED").forEach(milestone ->
                assertEquals(List.of(), runsOf(fact(1, "deliver", milestone, "TEST-a", PR)), milestone));
        assertEquals(List.of(), runsOf(fact(1, "verify", "PHASE_COMPLETED", "TEST-a", PR)));
    }
}
