package dev.codespire.orchestrator.work;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.store.HeldIn;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.sql.Connection;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** What keeps a build store from being deleted. */
@QuarkusTest
@TestSecurity(user = "TEST-delivery-admin", roles = {"spire-viewer", "spire-admin"})
class WorkBuildStoreUseIT extends WorkBuildStoreCase {

    @Test
    void aStoreIsKeptWhileAnOpenItemHasABuildInIt() throws Exception {
        UUID store = select("a");
        RunCommand.ExecuteWorkRun command = dispatch(55);
        selectDisk();
        refusesToDelete(store); // It is asked for, and the build still runs.
        ready(command, HeldIn.store(store));
        refusesToDelete(store);
        given().get(SETTING).then().body("earlier[0].waitingBuilds", equalTo(1)).body("earlier[0].newestKeptAt", notNullValue());

        execute("UPDATE work_item SET workflow_status = 'completed' WHERE id = ?", itemOf(command));

        given().get(SETTING).then().body("earlier[0].waitingBuilds", equalTo(0)).body("earlier[0].newestKeptAt", notNullValue());
        given().delete(SETTING + "/" + store).then().statusCode(200);
    }

    /** Raise limits goes on from the finished build, until the build is held. */
    @Test
    void aStoreIsKeptForAnItemStoppedAtALimit() throws Exception {
        UUID store = select("a");
        RunCommand.ExecuteWorkRun command = dispatch(55);
        ready(command, HeldIn.store(store));
        selectDisk();
        stopped(command, "policy_cap_reached");
        refusesToDelete(store);

        stopped(command, "gate_rejected");
        given().get(SETTING).then().body("earlier[0].waitingBuilds", equalTo(0));

        stopped(command, "policy_cap_reached");
        try (Connection c = dataSource.getConnection()) {
            WorkRunHoldOutbox.holdRunsOf(c, itemOf(command));
        }
        given().delete(SETTING + "/" + store).then().statusCode(200);
    }

    private void stopped(RunCommand.ExecuteWorkRun command, String reason) throws Exception {
        executeWith("UPDATE work_item SET workflow_status = 'stopped', reason = ? WHERE id = ?", reason, itemOf(command));
    }

    @Test
    void aStoreIsNotKeptForABuildThatStayedOnADisk() throws Exception {
        UUID store = select("a");
        ready(dispatch(55), HeldIn.disk(HeldIn.NOT_SUPPORTED));
        selectDisk();

        given().get(SETTING).then().body("earlier[0].waitingBuilds", equalTo(0));
        given().delete(SETTING + "/" + store).then().statusCode(200);
    }

    /** The object may be there, so the page must not say that nothing ever was. The build itself needs only its disk. */
    @Test
    void anUploadThatWasNotConfirmedIsShownAndKeepsNoStore() throws Exception {
        UUID store = select("a");
        ready(dispatch(55), HeldIn.disk("not_confirmed"));
        selectDisk();

        given().get(SETTING).then().body("earlier[0].waitingBuilds", equalTo(0)).body("earlier[0].newestKeptAt", nullValue())
                .body("earlier[0].newestSentAt", notNullValue());
        given().delete(SETTING + "/" + store).then().statusCode(200);
    }

    /** It may have been stopped after its upload, and it never said where its build is. */
    @Test
    void aRunThatFailedWithoutAReadyMayHaveSentItsBuild() throws Exception {
        select("a");
        RunCommand.ExecuteWorkRun command = dispatch(55);
        selectDisk();
        given().get(SETTING).then().body("earlier[0].newestSentAt", nullValue()); // It still runs.

        saga.on(new RunResult.RunFailed(command.runId(), "AGENT_FAILED", "TEST-failure", false, null, List.of()));

        given().get(SETTING).then().body("earlier[0].newestKeptAt", nullValue()).body("earlier[0].newestSentAt", notNullValue());
    }

    @Test
    void aRunThatCertainlySentNothingIsNotShown() throws Exception {
        select("a");
        RunCommand.ExecuteWorkRun command = dispatch(55);
        ready(command, HeldIn.disk(HeldIn.NOT_SUPPORTED));
        selectDisk();
        given().get(SETTING).then().body("earlier[0].newestSentAt", nullValue());

        execute("UPDATE factory_run SET held_why = 'keys_unreadable' WHERE run_id = ?", command.runId());
        given().get(SETTING).then().body("earlier[0].newestSentAt", nullValue());

        execute("UPDATE factory_run SET held_why = NULL, held_in = 'NONE' WHERE run_id = ?", command.runId());
        given().get(SETTING).then().body("earlier[0].newestSentAt", nullValue());

        execute("UPDATE factory_run SET held_in = 'DISK' WHERE run_id = ?", command.runId());
        given().get(SETTING).then().body("earlier[0].newestSentAt", notNullValue());
    }

    private static void refusesToDelete(UUID store) {
        given().delete(SETTING + "/" + store).then().statusCode(409).body(containsString("1 build(s)"));
    }
}
