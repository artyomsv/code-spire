package dev.codespire.orchestrator.work;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

@QuarkusTest
@TestSecurity(user = "TEST-operator", roles = "spire-admin")
class WorkItemCostChangeTriggersTest extends WorkCostFixture {
    private static final Duration QUIET = Duration.ofMillis(300);

    @BeforeEach
    void admitTheItem() throws Exception {
        intake.accept(signed("900123"));
    }

    @Test
    void runAssociationAndLiveChargeChangesNotifyOnlyTheirOwners() throws Exception {
        try (NoticeTap tap = NoticeTap.listen()) {
            tap.drain(QUIET);
            String run = finished(null, "SPEC", 1);
            UUID charge = seat(run, new Dimension("spec", "INPUT"), 20_000L);
            assertEquals(List.of(), tap.drain(QUIET));
            executeWith("UPDATE factory_run SET work_item_id=? WHERE run_id=?", itemId, run);
            assertEquals(List.of(itemId), tap.drain(QUIET));
            review(run);
            assertEquals(List.of(), tap.drain(QUIET));

            executeWith("UPDATE llm_charge SET list_cost_millicents=42 WHERE id=?", charge);
            assertEquals(List.of(itemId), tap.drain(QUIET));
            executeWith("UPDATE llm_charge SET archived_at=now() WHERE id=?", charge);
            assertEquals(List.of(itemId), tap.drain(QUIET));
            executeWith("UPDATE llm_charge SET archived_at=NULL WHERE id=?", charge);
            assertEquals(List.of(itemId), tap.drain(QUIET));

            moveChargeAndRun(tap, run, charge);
        }
    }

    private void moveChargeAndRun(NoticeTap tap, String run, UUID charge) throws Exception {
        String other = copyItem(itemId);
        assertEquals(List.of(other), tap.drain(QUIET));
        String build = finished(other, "BUILD", 2);
        assertEquals(List.of(other), tap.drain(QUIET));
        executeWith("UPDATE llm_charge SET subject_id=? WHERE id=?", build, charge);
        assertEquals(Set.of(itemId, other), Set.copyOf(tap.drain(QUIET)));
        executeWith("DELETE FROM llm_charge WHERE id=?", charge);
        assertEquals(List.of(other), tap.drain(QUIET));
        executeWith("UPDATE factory_run SET work_item_id=? WHERE run_id=?", other, run);
        assertEquals(Set.of(itemId, other), Set.copyOf(tap.drain(QUIET)));
        executeWith("DELETE FROM factory_run WHERE run_id=?", run);
        assertEquals(List.of(other), tap.drain(QUIET));
    }

    @Test
    void chargeInsertNotifiesOnCommitAndRolledBackPriceAndRunChangesStayQuiet() throws Exception {
        String run = finished(itemId, "PLAN", 1);
        try (NoticeTap tap = NoticeTap.listen(); Connection c = dataSource.getConnection()) {
            tap.drain(QUIET);
            UUID charge = seat(run, new Dimension("plan", "INPUT"), 0L);
            assertEquals(List.of(itemId), tap.drain(QUIET));
            c.setAutoCommit(false);
            try (PreparedStatement price = c.prepareStatement("UPDATE llm_charge SET list_cost_millicents=99 WHERE id=?");
                 PreparedStatement detach = c.prepareStatement("UPDATE factory_run SET work_item_id=NULL WHERE run_id=?")) {
                price.setObject(1, charge);
                detach.setString(1, run);
                assertEquals(1, price.executeUpdate());
                assertEquals(1, detach.executeUpdate());
            } finally {
                c.rollback();
                c.setAutoCommit(true);
            }
            assertEquals(List.of(), tap.drain(QUIET));
        }
    }
}
