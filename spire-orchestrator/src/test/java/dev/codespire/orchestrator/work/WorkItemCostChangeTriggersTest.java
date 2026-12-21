package dev.codespire.orchestrator.work;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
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

    @Inject WorkCostPublisher publisher;

    private List<String> publishAndDrain(NoticeTap tap) throws Exception {
        publisher.publish();
        return tap.drain(QUIET);
    }

    @BeforeEach
    void admitTheItem() throws Exception {
        while (count("SELECT count(*) FROM work_cost_change") > 0) publisher.publish();
        intake.accept(signed("900123"));
    }

    @Test
    void runAssociationAndLiveChargeChangesNotifyOnlyTheirOwners() throws Exception {
        try (NoticeTap tap = NoticeTap.listen()) {
            publishAndDrain(tap);
            String run = finished(null, "SPEC", 1);
            UUID charge = seat(run, new Dimension("spec", "INPUT"), 20_000L);
            assertEquals(List.of(), publishAndDrain(tap));
            executeWith("UPDATE factory_run SET work_item_id=? WHERE run_id=?", itemId, run);
            assertEquals(List.of(itemId), publishAndDrain(tap));
            review(run);
            assertEquals(List.of(), publishAndDrain(tap));

            executeWith("UPDATE llm_charge SET list_cost_millicents=42 WHERE id=?", charge);
            assertEquals(List.of(itemId), publishAndDrain(tap));
            executeWith("UPDATE llm_charge SET archived_at=now() WHERE id=?", charge);
            assertEquals(List.of(itemId), publishAndDrain(tap));
            executeWith("UPDATE llm_charge SET archived_at=NULL WHERE id=?", charge);
            assertEquals(List.of(itemId), publishAndDrain(tap));

            moveChargeAndRun(tap, run, charge);
        }
    }

    private void moveChargeAndRun(NoticeTap tap, String run, UUID charge) throws Exception {
        String other = copyItem(itemId);
        assertEquals(List.of(other), publishAndDrain(tap));
        String build = finished(other, "BUILD", 2);
        assertEquals(List.of(other), publishAndDrain(tap));
        executeWith("UPDATE llm_charge SET subject_id=? WHERE id=?", build, charge);
        assertEquals(Set.of(itemId, other), Set.copyOf(publishAndDrain(tap)));
        executeWith("DELETE FROM llm_charge WHERE id=?", charge);
        assertEquals(List.of(other), publishAndDrain(tap));
        executeWith("UPDATE factory_run SET work_item_id=? WHERE run_id=?", other, run);
        assertEquals(Set.of(itemId, other), Set.copyOf(publishAndDrain(tap)));
        executeWith("DELETE FROM factory_run WHERE run_id=?", run);
        assertEquals(List.of(other), publishAndDrain(tap));
    }

    @Test
    void payerAndOutcomeChangesRefreshMissingPricesWithoutLedgerWrites() throws Exception {
        String run = finished(itemId, "BUILD", 1);
        publisher.publish();
        try (NoticeTap tap = NoticeTap.listen()) {
            executeWith("UPDATE factory_run SET paid_by='SUBSCRIPTION' WHERE run_id=?", run);
            assertEquals(List.of(itemId), publishAndDrain(tap));
            executeWith("UPDATE factory_run SET status='running', ended_at=NULL WHERE run_id=?", run);
            assertEquals(List.of(itemId), publishAndDrain(tap));
            executeWith("UPDATE factory_run SET status='failed', ended_at=now(), failure_cause='CLONE_FAILED' WHERE run_id=?", run);
            assertEquals(List.of(itemId), publishAndDrain(tap));
            executeWith("UPDATE factory_run SET failure_cause='AGENT_FAILED' WHERE run_id=?", run);
            assertEquals(List.of(itemId), publishAndDrain(tap));
        }
    }

    @Test
    void latePriceCommitReachesTheNewOwnerEvenAfterPublicationRollback() throws Exception {
        String run = finished(itemId, "PLAN", 1);
        String other = copyItem(itemId);
        UUID charge = seat(run, new Dimension("plan", "INPUT"), 0L);
        publisher.publish();
        try (NoticeTap tap = NoticeTap.listen(); Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try (var price = c.prepareStatement("UPDATE llm_charge SET list_cost_millicents=42 WHERE id=?");
                 var attempt = c.createStatement()) {
                price.setObject(1, charge);
                assertEquals(1, price.executeUpdate());
                executeWith("UPDATE factory_run SET work_item_id=? WHERE run_id=?", other, run);
                assertEquals(Set.of(itemId, other), Set.copyOf(publishAndDrain(tap)));
                c.commit();
                assertEquals(List.of(), tap.drain(QUIET));
                attempt.execute(WorkCostPublisher.PUBLISH);
            } finally {
                c.rollback();
                c.setAutoCommit(true);
            }
            assertEquals(42, count("SELECT list_cost_millicents FROM llm_charge WHERE id=?", charge));
            assertEquals(List.of(other), publishAndDrain(tap));
            assertEquals(List.of(), publishAndDrain(tap));
        }
    }

    @Test
    void chargeInsertNotifiesOnCommitAndRolledBackPriceAndRunChangesStayQuiet() throws Exception {
        String run = finished(itemId, "PLAN", 1);
        try (NoticeTap tap = NoticeTap.listen(); Connection c = dataSource.getConnection()) {
            publishAndDrain(tap);
            UUID charge = seat(run, new Dimension("plan", "INPUT"), 0L);
            assertEquals(List.of(itemId), publishAndDrain(tap));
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
            assertEquals(List.of(), publishAndDrain(tap));
        }
    }
}
