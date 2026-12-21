package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkPolicyLimits;
import dev.codespire.contract.work.WorkProgress;
import dev.codespire.orchestrator.factory.RunCost;
import dev.codespire.orchestrator.factory.WorkItemCostReader.Costs;
import dev.codespire.orchestrator.factory.WorkItemCostReader.Run;
import dev.codespire.orchestrator.readmodel.SeatCost;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-operator", roles = "spire-admin")
class WorkItemCostsTest extends WorkCostFixture {
    private Costs bothReads() {
        WorkItemResource.View detail = resource.get(itemId);
        WorkItemResource.View listed = resource.list("0", "200", detail.workflowStatus()).items().stream()
                .filter(item -> item.id().equals(itemId)).findFirst().orElseThrow();
        assertEquals(detail.costs(), listed.costs());
        assertEquals(detail.progress(), listed.progress());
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
        // The copied row has no event stream. Keep it outside the requested page.
        String other = copyItem(itemId);
        executeWith("UPDATE work_item SET workflow_status='TEST-other' WHERE id=?", other);
        seat(finished(other, "BUILD", 1), new Dimension("other", "INPUT"), 300L);

        assertEquals(new Costs(0, new SeatCost(2, 0, 69_000, 0, 0), List.of(
                new Run(spec, "SPEC", RunCost.zero(), RunCost.of(20_000)),
                new Run(build, "BUILD", RunCost.zero(), RunCost.of(49_000)))), bothReads());
        String retry = finished(itemId, "BUILD", 3);
        api(retry, new Dimension("retry", "INPUT"), 700L);
        Costs mixed = bothReads();
        assertEquals(new SeatCost(2, 1, 69_000, 0, 0), mixed.seatCost());
        assertEquals(700, mixed.costMillicents());
        assertEquals(new Run(retry, "BUILD", RunCost.of(700), null), mixed.runs().getLast());

        checkLimits(initial, price);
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
        assertEquals(new Costs(0, new SeatCost(0, 0, 0, 0, 0),
                List.of(new Run(run, "REVIEW", RunCost.unknown(), null))), bothReads());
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
        assertEquals(new Run(missing, "BUILD", RunCost.unknown(), RunCost.unknown()), partial.runs().getLast());
        executeWith("UPDATE factory_run SET failure_cause='PUSH_FAILED' WHERE run_id=?", failed);
        assertEquals(new SeatCost(2, 2, 20_000, 1, 1), bothReads().seatCost());
        seat(missing, new Dimension("late", "INPUT"), 0L);
        assertEquals(new SeatCost(2, 2, 20_000, 0, 1), bothReads().seatCost());
        assertEquals(700, bothReads().costMillicents());
    }

    @Test
    void knownZeroNoChargesAndPartialCallsRemainDistinctForEachPayer() throws Exception {
        intake.accept(signed("900123"));
        String plan = finished(itemId, "PLAN", 1);
        assertEquals(List.of(new Run(plan, "PLAN", RunCost.unknown(), null)), bothReads().runs());
        seat(plan, new Dimension("free", "INPUT"), 0L);
        assertEquals(new Costs(0, new SeatCost(1, 0, 0, 0, 0),
                List.of(new Run(plan, "PLAN", RunCost.zero(), RunCost.zero()))), bothReads());

        seat(plan, new Dimension("partial", "INPUT"), 12L);
        seat(plan, new Dimension("partial", "OUTPUT"), null);
        seat(plan, new Dimension("partial", "REASONING"), null);
        assertEquals(new Run(plan, "PLAN", RunCost.zero(), RunCost.unknown()), bothReads().runs().getFirst());
        String build = finished(itemId, "BUILD", 2);
        api(build, new Dimension("api", "INPUT"), 8L);
        api(build, new Dimension("api", "OUTPUT"), null);
        api(build, new Dimension("api", "REASONING"), null);
        Costs partial = bothReads();
        assertEquals(new SeatCost(2, 1, 12, 1, 1), partial.seatCost());
        assertEquals(8, partial.costMillicents());
        assertEquals(new Run(build, "BUILD", RunCost.unknown(), null), partial.runs().getLast());
    }
}
