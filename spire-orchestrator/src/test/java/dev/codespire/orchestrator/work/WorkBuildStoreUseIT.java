package dev.codespire.orchestrator.work;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.store.HeldIn;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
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

    @Test
    void aStoreIsNotKeptForABuildThatStayedOnADisk() throws Exception {
        UUID store = select("a");
        ready(dispatch(55), HeldIn.disk(HeldIn.NOT_SUPPORTED));
        selectDisk();

        given().get(SETTING).then().body("earlier[0].waitingBuilds", equalTo(0));
        given().delete(SETTING + "/" + store).then().statusCode(200);
    }

    private static void refusesToDelete(UUID store) {
        given().delete(SETTING + "/" + store).then().statusCode(409).body(containsString("1 build(s)"));
    }
}
