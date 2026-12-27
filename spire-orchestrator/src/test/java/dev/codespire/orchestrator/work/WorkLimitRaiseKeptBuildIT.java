package dev.codespire.orchestrator.work;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkLimitRaise;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Raise limits needs the finished build that the item goes on from, or its checkpoint (artyomsv/code-spire#755). */
@QuarkusTest
@TestSecurity(user = "TEST-spec-admin", roles = "spire-admin")
class WorkLimitRaiseKeptBuildIT extends WorkLimitRaiseFixture {
    private static final String BUILD_ENDED = "limit_build_ended";

    @AfterEach
    void forgetTheStores() throws SQLException {
        new SelectedStores(dataSource).clear();
    }

    /** The build passed its verify when the item's time was used up, so only its delivery is left. */
    private String stoppedAtDeliver(int number) throws Exception {
        String id = builtWithin(number, WALL - 1);
        verifier.drain();
        verifyResults.apply(passed(verifies.getLast()));
        assertState(store.load(id), "deliver", "stopped", "policy_cap_reached");
        return id;
    }

    private void buildsHeld(String id) {
        QuarkusTransaction.requiringNew().run(() -> {
            try (Connection c = dataSource.getConnection()) {
                WorkRunHoldOutbox.holdRunsOf(c, id);
            } catch (SQLException failure) {
                throw new IllegalStateException(failure);
            }
        });
    }

    private long holds(String id) throws SQLException {
        return count("SELECT count(*) FROM work_run_hold_outbox h JOIN work_run_effect e ON e.run_id=h.run_id WHERE e.work_item_id=?", id);
    }

    private static void clockAt(Instant now) {
        QuarkusMock.installMockForType(new WorkClock() {
            @Override public Instant now() { return now; }
        }, WorkClock.class);
    }

    @Test
    void lateRunAssociationLeavesALimitStopAvailableForRaise() throws Exception {
        String id = stoppedAtDeliver(319);
        try (Connection c = dataSource.getConnection()) {
            WorkRunHoldOutbox.holdLateRun(c, last().runId());
        }
        assertEquals(0, holds(id));
    }

    @Test
    void theParkedBuildIsDeliveredAtItsVerifiedHead() throws Exception {
        String id = stoppedAtDeliver(312);
        String parked = last().runId();
        new LimitRaiseCalls.MappedLabel(policies, repository, "TEST-autonomous").limitedTo(limits(5, MORE_WALL));
        extraProfiles.add(LimitRaiseCalls.newCeiling(policies, repository, limits(5, MORE_WALL)).id());

        LimitRaiseCalls.post(id, store.history(id).size(), LimitRaiseCalls.Raise.adoptedLimits(
                new WorkLimitRaise.Numbers(3600, 5, 20, MORE_WALL, 2_000_000, 40, 15))).statusCode(200);

        WorkItemEvent item = store.load(id);
        assertState(item, "deliver", "active", "phase_started");
        List<RunCommand.PublishWorkRun> permits = capturePermits();
        delivery.advance(item.progress().attemptId());
        assertEquals(1, permits.size());
        assertEquals(parked, permits.getFirst().runId());
        assertEquals(STEP_ONE, permits.getFirst().permit().head());
        dispatcher.drain();
        assertEquals(1, heldCommands.size(), "nothing is built again");
        assertEquals(1, item.progress().runs());
    }

    @Test
    void aBuildThatWasEndedCannotBeRaised() throws Exception {
        String id = stoppedAtDeliver(308);
        LimitRaiseCalls.preview(id).statusCode(200);
        buildsHeld(id);

        LimitRaiseCalls.preview(id).statusCode(409).body("reason", equalTo(BUILD_ENDED));
        refused(id, LimitRaiseCalls.Raise.moreBuilds(1, runs(6)), BUILD_ENDED);
    }

    /** The sweep that writes the hold has not run yet. */
    @Test
    void theDeadlineEndsTheBuildBeforeItsHoldIsWritten() throws Exception {
        String id = stoppedAtDeliver(313);
        Instant deadline = store.history(id).getLast().occurredAt().plusSeconds(3600);
        assertEquals(deadline, resource.get(id).limitStop().buildKeptUntil());
        clockAt(deadline.minusSeconds(1));
        LimitRaiseCalls.preview(id).statusCode(200);

        clockAt(deadline);

        LimitRaiseCalls.preview(id).statusCode(409).body("reason", equalTo(BUILD_ENDED));
        refused(id, LimitRaiseCalls.Raise.moreBuilds(1, runs(6)), BUILD_ENDED);
        assertEquals(0, holds(id));
    }

    /** A plan step can still start from a checkpoint after the hold, but not when the store that has it was deleted. */
    @Test
    void aPlanCannotGoOnWhenTheStoreOfItsCheckpointIsDeleted() throws Exception {
        String id = stoppedBeforeStepTwo(314);
        UUID kept = storeOfStepOne(id);
        given().delete(SelectedStores.SETTING + "/" + kept).then().statusCode(409);
        buildsHeld(id);
        LimitRaiseCalls.preview(id).statusCode(200);

        given().delete(SelectedStores.SETTING + "/" + kept).then().statusCode(200);

        LimitRaiseCalls.preview(id).statusCode(409).body("reason", equalTo(BUILD_ENDED));
        refused(id, LimitRaiseCalls.Raise.moreBuilds(1, runs(3)), BUILD_ENDED);
    }

    @Test
    void aPlanGoesOnAfterTheHoldWhileTheStoreIsThere() throws Exception {
        String id = stoppedBeforeStepTwo(315);
        storeOfStepOne(id);
        buildsHeld(id);

        LimitRaiseCalls.post(id, store.history(id).size(), LimitRaiseCalls.Raise.moreBuilds(1, runs(3))).statusCode(200);

        assertState(store.load(id), "build", "active", "phase_started");
    }

    /** Step 1's checkpoint is in a store that new builds no longer use. */
    private UUID storeOfStepOne(String id) throws SQLException {
        SelectedStores stores = new SelectedStores(dataSource);
        UUID kept = stores.select("a");
        stores.selectDisk();
        String run = store.load(id).steps().chainRun().orElseThrow().execution().runId();
        executeWith("UPDATE factory_run SET held_in='STORE', held_store_id=? WHERE run_id=?", kept, run);
        return kept;
    }
}
