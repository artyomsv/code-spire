package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.work.WorkPolicyLimits;
import dev.codespire.contract.work.WorkProgress;
import dev.codespire.orchestrator.factory.RunCost;
import dev.codespire.orchestrator.factory.WorkItemCostReader.Costs;
import dev.codespire.orchestrator.factory.WorkItemCostReader.Paid;
import dev.codespire.orchestrator.factory.WorkItemCostReader.Run;
import dev.codespire.orchestrator.readmodel.SeatCost;
import dev.codespire.worksource.WorkIssueLocation;
import dev.codespire.worksource.WorkIssueRef;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.net.URI;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-operator", roles = "spire-admin")
class WorkItemCostsTest extends WorkCostFixture {
    private List<WorkItemResource.View> listedItems(String status) {
        var params = new WorkItemListParams();
        params.offset = "0";
        params.limit = "200";
        params.status = status;
        params.repo = repository.toString();
        return resource.list(params).items();
    }

    /** The status the list files an item under: one that the factory prepares is not among awaiting_input (artyomsv/code-spire#613). */
    private static String listStatus(WorkItemResource.View item) {
        return item.preparing() ? WorkItemListQuery.PREPARING : item.workflowStatus();
    }

    /** What a run cost, without what became of it. */
    private record Priced(String runId, String kind, RunCost cost, RunCost listCost) {}

    private static List<Priced> priced(Costs costs) {
        return costs.runs().stream().map(run -> new Priced(run.runId(), run.kind(), run.cost(), run.listCost())).toList();
    }

    private Costs bothReads() {
        WorkItemResource.View detail = resource.get(itemId);
        WorkItemResource.View listed = listedItems(listStatus(detail)).stream()
                .filter(item -> item.id().equals(itemId)).findFirst().orElseThrow();
        assertEquals(detail.costs(), listed.costs());
        assertEquals(detail.queue(), listed.queue());
        assertEquals(detail.progress(), listed.progress());
        assertEquals(detail.preparing(), listed.preparing());
        return detail.costs();
    }

    @Test
    void finishedRunsAcrossGenerationsKeepListPricesOutOfSpendAndLimits() throws Exception {
        intake.accept(signed("900123"));
        WorkProgress initial = resource.get(itemId).progress();
        assertEquals(Costs.EMPTY, bothReads());
        String spec = finished(itemId, "SPEC", 1);
        String build = finished(itemId, "BUILD", 2);
        seat(spec, new Dimension("spec", "INPUT"), 10_000L);
        seat(spec, new Dimension("spec", "OUTPUT"), 10_000L);
        UUID price = seat(build, new Dimension("build", "INPUT"), 49_000L);
        UUID archived = seat(build, new Dimension("old", "INPUT"), 100L);
        executeWith("UPDATE llm_charge SET archived_at=now() WHERE id=?", archived);
        review(build);
        checkPageIsolation(spec, build);

        Costs seats = bothReads();
        assertEquals(new SeatCost(2, 0, 69_000, 0, 0), seats.seatCost());
        assertEquals(0, seats.costMillicents());
        assertEquals(List.of(new Priced(spec, "SPEC", RunCost.zero(), RunCost.of(20_000)),
                new Priced(build, "BUILD", RunCost.zero(), RunCost.of(49_000))), priced(seats));
        String retry = finished(itemId, "BUILD", 3);
        api(retry, new Dimension("retry", "INPUT"), 700L);
        Costs mixed = bothReads();
        assertEquals(new SeatCost(2, 1, 69_000, 0, 0), mixed.seatCost());
        assertEquals(700, mixed.costMillicents());
        assertEquals(new Priced(retry, "BUILD", RunCost.of(700), null), priced(mixed).getLast());

        checkLimits(initial, price);
    }

    @Test
    void aRunCarriesItsStatusItsTimesAndWhatItWasFor() throws Exception {
        intake.accept(signed("900123"));
        String failed = finished(itemId, "BUILD", 1);
        executeWith("UPDATE factory_run SET status='failed', failure_cause='AGENT_FAILED', step_index=2 WHERE run_id=?", failed);
        inGeneration(failed, 1);
        String running = finished(itemId, "BUILD", 2);
        executeWith("UPDATE factory_run SET status='running', ended_at=NULL WHERE run_id=?", running);
        inGeneration(running, 2);

        List<Run> runs = bothReads().runs();
        Run first = runs.getFirst();
        assertEquals(List.of("failed", 1L, 2), List.of(first.status(), first.generation(), first.stepIndex()));
        assertTrue(first.startedAt().isBefore(first.endedAt()));
        assertEquals(RunFailureCause.describe("AGENT_FAILED"), first.failure());
        Run second = runs.getLast();
        assertEquals(List.of("running", 2L), List.of(second.status(), second.generation()));
        assertNull(second.stepIndex());
        assertNotNull(second.startedAt());
        assertNull(second.endedAt());
        assertNull(second.failure());
    }

    @Test
    void aRunCarriesTheKnownPartOfItsCostAndTheCallsWithoutAPrice() throws Exception {
        intake.accept(signed("900123"));
        String early = finished(itemId, "BUILD", 1);
        executeWith("UPDATE factory_run SET status='failed', failure_cause='CLONE_FAILED' WHERE run_id=?", early);
        finished(itemId, "BUILD", 2);
        String free = finished(itemId, "BUILD", 3);
        api(free, new Dimension("free", "INPUT"), 0L);
        String partial = finished(itemId, "BUILD", 4);
        api(partial, new Dimension("api", "INPUT"), 100L);
        api(partial, new Dimension("api", "OUTPUT"), null);
        String seat = finished(itemId, "BUILD", 5);
        seat(seat, new Dimension("seat", "INPUT"), 700L);
        seat(seat, new Dimension("seat", "OUTPUT"), null);

        Costs costs = bothReads();
        assertEquals(List.of(paid(0, new SeatCost(0, 0, 0, 0, 0)), paid(0, new SeatCost(0, 1, 0, 0, 1)),
                paid(0, new SeatCost(0, 1, 0, 0, 0)), paid(100, new SeatCost(0, 1, 0, 0, 1)),
                paid(0, new SeatCost(1, 0, 700, 1, 0))), costs.runs().stream().map(Run::paid).toList());
        assertEquals(paid(100, new SeatCost(1, 3, 700, 1, 2)), paid(costs.costMillicents(), costs.seatCost()));
    }

    private static Paid paid(long real, SeatCost seat) {
        return new Paid(real, seat);
    }

    private void checkPageIsolation(String spec, String build) throws Exception {
        var registered = sources.get(source).orElseThrow();
        var ref = new WorkIssueRef(issue.ref().type(), issue.ref().origin(), "10001", "50002");
        var location = new WorkIssueLocation(ref, "43", URI.create(forge.baseUrl() + "/" + scope + "/issues/43"));
        var evidence = WorkEvidence.collect(() -> sources.client(registered), issue, null);
        assertNull(evidence.failure());
        String other = store.reconcile(registered, policies.get(repository).revision(),
                new WorkEvidence(location, evidence.labels(), null), "TEST-second-item");
        extraItems.add(other);
        String second = finished(other, "BUILD", 1);
        seat(second, new Dimension("other", "INPUT"), 300L);

        var rows = listedItems(listStatus(resource.get(itemId)));
        Costs first = rows.stream().filter(row -> row.id().equals(itemId)).findFirst().orElseThrow().costs();
        Costs last = rows.stream().filter(row -> row.id().equals(other)).findFirst().orElseThrow().costs();
        assertEquals(69_000, first.seatCost().listCostMillicents());
        assertEquals(List.of(spec, build), first.runs().stream().map(Run::runId).toList());
        assertEquals(300, last.seatCost().listCostMillicents());
        assertEquals(List.of(second), last.runs().stream().map(Run::runId).toList());
    }

    @Test
    void aReviewCallMatchedByTheRunsPageIsStillOutsideTheItem() throws Exception {
        intake.accept(signed("900123"));
        String run = finished(itemId, "BUILD", 1);
        executeWith("""
                UPDATE factory_run SET kind='REVIEW', review_id=?, review_call_slot='slot',
                    review_pr_id=1, review_round=1 WHERE run_id=?
                """, run, run);
        review(run);
        Costs outside = bothReads();
        assertEquals(new SeatCost(0, 0, 0, 0, 0), outside.seatCost());
        assertEquals(List.of(new Priced(run, "REVIEW", RunCost.unknown(), null)), priced(outside));
    }

    private void checkLimits(WorkProgress initial, UUID price) throws Exception {
        WorkPolicyLimits limits = new WorkPolicyLimits(60, 5, 5, 60, 1000, 5, Set.of());
        assertTrue(initial.within(limits, "build"));
        executeWith("UPDATE llm_charge SET list_cost_millicents=9000000 WHERE id=?", price);
        Costs changed = bothReads();
        assertEquals(9_020_000, changed.seatCost().listCostMillicents());
        assertEquals(700, changed.costMillicents());
        assertEquals(RunCost.zero(), changed.runs().get(1).cost());
        WorkProgress progress = resource.get(itemId).progress();
        assertEquals(initial, progress);
        assertTrue(progress.within(limits, "build"));
    }

    @Test
    void heldStepExpectsItsChargeBeforeDelivery() throws Exception {
        intake.accept(signed("900123"));
        seat(finished(itemId, "SPEC", 1), new Dimension("spec", "INPUT"), 20_000L);
        String held = finished(itemId, "BUILD", 2);
        executeWith("""
                UPDATE factory_run SET status='awaiting_delivery', ended_at=NULL, paid_by='SUBSCRIPTION',
                    work_ready_at=now(), checkpoint_head=repeat('b',40) WHERE run_id=?
                """, held);

        Costs partial = bothReads();
        assertEquals(new SeatCost(2, 0, 20_000, 1, 0), partial.seatCost());
        assertEquals(new Priced(held, "BUILD", RunCost.unknown(), RunCost.unknown()), priced(partial).getLast());

        seat(held, new Dimension("held", "INPUT"), 49_000L);
        assertEquals(new SeatCost(2, 0, 69_000, 0, 0), bothReads().seatCost());
    }

    @Test
    void missingTerminalChargesMarkOnlyTheirOwnPayerIncomplete() throws Exception {
        intake.accept(signed("900123"));
        seat(finished(itemId, "SPEC", 1), new Dimension("spec", "INPUT"), 20_000L);
        api(finished(itemId, "PLAN", 2), new Dimension("plan", "INPUT"), 700L);
        String pending = finished(itemId, "BUILD", 3);
        executeWith("UPDATE factory_run SET status='running', ended_at=NULL WHERE run_id=?", pending);
        String failed = finished(itemId, "BUILD", 4);
        executeWith("UPDATE factory_run SET status='failed', failure_cause='CLONE_FAILED' WHERE run_id=?", failed);
        assertEquals(new SeatCost(1, 1, 20_000, 0, 0), bothReads().seatCost());

        String missing = finished(itemId, "BUILD", 5);
        executeWith("UPDATE factory_run SET paid_by='SUBSCRIPTION' WHERE run_id=?", missing);
        Costs partial = bothReads();
        assertEquals(new SeatCost(2, 1, 20_000, 1, 0), partial.seatCost());
        assertEquals(new Priced(missing, "BUILD", RunCost.unknown(), RunCost.unknown()), priced(partial).getLast());
        executeWith("UPDATE factory_run SET failure_cause='PUSH_TRANSPORT_FAILED' WHERE run_id=?", failed);
        assertEquals(new SeatCost(2, 2, 20_000, 1, 1), bothReads().seatCost());
        seat(missing, new Dimension("late", "INPUT"), 0L);
        assertEquals(new SeatCost(2, 2, 20_000, 0, 1), bothReads().seatCost());
        assertEquals(700, bothReads().costMillicents());
    }

    @Test
    void knownZeroNoChargesAndPartialCallsRemainDistinctForEachPayer() throws Exception {
        intake.accept(signed("900123"));
        String plan = finished(itemId, "PLAN", 1);
        assertEquals(List.of(new Priced(plan, "PLAN", RunCost.unknown(), null)), priced(bothReads()));
        seat(plan, new Dimension("free", "INPUT"), 0L);
        Costs free = bothReads();
        assertEquals(new SeatCost(1, 0, 0, 0, 0), free.seatCost());
        assertEquals(List.of(new Priced(plan, "PLAN", RunCost.zero(), RunCost.zero())), priced(free));

        seat(plan, new Dimension("partial", "INPUT"), 12L);
        seat(plan, new Dimension("partial", "OUTPUT"), null);
        seat(plan, new Dimension("partial", "REASONING"), null);
        assertEquals(new Priced(plan, "PLAN", RunCost.zero(), RunCost.unknown()), priced(bothReads()).getFirst());
        String build = finished(itemId, "BUILD", 2);
        api(build, new Dimension("api", "INPUT"), 8L);
        api(build, new Dimension("api", "OUTPUT"), null);
        api(build, new Dimension("api", "REASONING"), null);
        Costs partial = bothReads();
        assertEquals(new SeatCost(2, 1, 12, 1, 1), partial.seatCost());
        assertEquals(8, partial.costMillicents());
        assertEquals(new Priced(build, "BUILD", RunCost.unknown(), null), priced(partial).getLast());
    }
}
