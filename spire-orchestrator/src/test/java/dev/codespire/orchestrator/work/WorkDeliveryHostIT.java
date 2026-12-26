package dev.codespire.orchestrator.work;

import static dev.codespire.orchestrator.work.HostReports.HOST_A;
import static dev.codespire.orchestrator.work.HostReports.HOST_B;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunWorkHeldElsewhere;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import dev.codespire.contract.store.HeldIn;
import dev.codespire.contract.store.HostPlace;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.sql.SQLException;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A verified build that is on host A, and whether a permit goes out for it (artyomsv/code-spire#680). */
@QuarkusTest
@TestSecurity(user = "TEST-delivery-admin", roles = {"spire-viewer", "spire-admin"})
class WorkDeliveryHostIT extends WorkBuildStoreCase {

    @Inject RunWorkerStatusConsumer statuses;

    private HostReports hosts;
    private RunCommand.ExecuteWorkRun build;
    private UUID attempt;

    @BeforeEach
    void noWorkerYet() throws SQLException {
        executeWith("DELETE FROM run_worker");
        hosts = new HostReports(statuses, factorySlots);
    }

    private void aDeliveryOf(HeldIn place) throws Exception {
        build = dispatch(55);
        ready(build, place);
        attempt = verifyPassed(itemOf(build));
    }

    private void aDeliveryOnHostA() throws Exception {
        aDeliveryOf(HeldIn.disk(null).at(HOST_A));
    }

    private boolean isInTheBell() {
        return bell.collect().stream().filter(row -> WorkAttentionRows.DELIVERY_HOST_AWAY.equals(row.code()))
                .anyMatch(row -> ("/work-items/" + itemOf(build)).equals(row.action()));
    }

    private void assertWaits() throws Exception {
        delivery.advance(attempt);

        assertEquals(0, permits.size());
        assertEquals(1, effects(attempt, "state = 'pending' AND reason = 'build_host_away' AND not_before > now()"));
    }

    private void assertGoesOut() throws Exception {
        delivery.advance(attempt);

        assertEquals(1, permits.size());
        assertEquals(1, effects(attempt, "state = 'publishing' AND reason IS NULL"));
    }

    /** A permit that nobody takes stops the item when it ends. */
    @Test
    void noPermitGoesToAHostThatIsAwayAndItIsDeliveredWhenItIsBack() throws Exception {
        aDeliveryOnHostA();
        hosts.takesBuilds(HOST_B);

        assertWaits();
        shownOnItem(build, "build_host_away");
        assertTrue(isInTheBell());

        hosts.takesBuilds(HOST_A);
        assertGoesOut();
        shownOnItem(build, null);
        assertEquals(false, isInTheBell());
        assertTrue(cancelled.isEmpty());
    }

    @Test
    void aWorkerThatStoppedOrWentSilentIsAway() throws Exception {
        aDeliveryOnHostA();
        hosts.stops(HOST_A);
        assertWaits();

        hosts.takesBuilds(HOST_A);
        executeWith("UPDATE run_worker SET seen_at=now()-interval '91 seconds'");
        assertWaits();
    }

    @Test
    void aWorkerWithItsLaneOffStillDelivers() throws Exception {
        aDeliveryOnHostA();
        hosts.takesNoBuilds(HOST_A);

        assertGoesOut();
    }

    @Test
    void aStoredBuildIsDeliveredByTheOtherHost() throws Exception {
        aDeliveryOf(HeldIn.store(select("a")).at(HostPlace.anyOf("DOCKER")));
        hosts.takesBuilds(HOST_B);

        assertGoesOut();
    }

    @Test
    void withNoWorkerEverReportedItIsAsBefore() throws Exception {
        aDeliveryOnHostA();

        assertGoesOut();
    }

    /** It does not say its host, and may be the one. */
    @Test
    void aWorkerOfAnOlderVersionGetsThePermit() throws Exception {
        aDeliveryOnHostA();
        hosts.takesBuilds(HOST_B);
        executeWith("INSERT INTO run_worker(worker_id,arm,build_slots,sequence,seen_at) VALUES ('TEST-older','DOCKER',1,1,now())");

        assertGoesOut();
    }

    /** Its run worker finds the build on its own disk and says so. */
    @Test
    void aHostWithANewNameStillDelivers() throws Exception {
        String newName = "docker:TEST-new-name";
        aDeliveryOnHostA();
        hosts.takesBuilds(newName);
        assertWaits();

        saga.on(new RunWorkHeldElsewhere(build.runId(), build.work().buildAttemptId(), build.runId(), newName, null));

        assertGoesOut();
    }

    /** The place was narrow, then the disk was dropped and host A left. A worker of host B says that it can read it too. */
    @Test
    void aBuildThatOnlyTheStoreHasIsDeliveredWithoutItsHost() throws Exception {
        aDeliveryOf(HeldIn.store(select("a")).at(HOST_A));
        hosts.takesBuilds(HOST_B);
        assertWaits();

        saga.on(new RunWorkHeldElsewhere(build.runId(), build.work().buildAttemptId(), build.runId(), HostPlace.anyOf("DOCKER"), null));

        assertGoesOut();
    }

    /** The wrong host was first. That says nothing about a store or a publisher, and not that the right host is away. */
    @Test
    void aPermitThatTheWrongHostGaveBackNamesNoReason() throws Exception {
        aDeliveryOnHostA();
        hosts.takesBuilds(HOST_A);
        assertGoesOut();

        saga.on(new RunWorkStoreUnavailable(build.runId(), attempt, permits.getLast().permit().issuedAt(),
                RunWorkStoreUnavailable.HELD_ELSEWHERE));

        assertEquals(1, effects(attempt, "state = 'pending' AND reason IS NULL AND not_before > now()"));
        assertEquals(false, isInTheBell());
        assertTrue(silent.isEmpty());
        delivery.advance(attempt);
        assertEquals(2, permits.size());
    }
}
