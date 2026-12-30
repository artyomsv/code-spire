package dev.codespire.orchestrator.work;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;

import dev.codespire.contract.attention.AttentionView;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.store.BuildStoreConnection;
import dev.codespire.contract.store.HeldIn;
import dev.codespire.contract.store.SealedBuildStore;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.attention.AttentionQueries;
import dev.codespire.orchestrator.buildstore.BuildStoreHealth;
import dev.codespire.orchestrator.factory.FactoryRunProjection;
import dev.codespire.orchestrator.factory.RunLaunch;
import dev.codespire.orchestrator.factory.RunResultSaga;
import io.quarkus.test.junit.QuarkusMock;
import jakarta.inject.Inject;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

/** Items whose builds are sent with a build store, a bus that keeps what is sent, and stores that can be silent. */
abstract class WorkBuildStoreCase extends WorkPreparedFixture {

    static final String SETTING = SelectedStores.SETTING;
    static final String SECRET_KEY = SelectedStores.SECRET_KEY;
    static final String HEAD = "b".repeat(40);

    @Inject WorkDelivery delivery;
    @Inject RunResultSaga saga;
    @Inject FactoryRunProjection runs;
    @Inject WorkItemControl control;
    @Inject AttentionQueries bell;
    @Inject EncryptionService encryption;

    final List<RunCommand.PublishWorkRun> permits = new ArrayList<>();
    final List<String> cancelled = new ArrayList<>();
    final Set<UUID> silent = new HashSet<>();
    /** The runs whose store was asked. */
    final List<String> asked = new ArrayList<>();

    @BeforeEach
    void aBusAndAStoreOfThisTest() {
        QuarkusMock.installMockForType(new WorkPublicationTransport() {
            @Override public RunLaunch.Outcome publish(RunCommand.PublishWorkRun command) {
                permits.add(command);
                return new RunLaunch.Dispatched();
            }
            @Override public void cancel(String id) {
                cancelled.add(id);
            }
        }, WorkPublicationTransport.class);
        silentStores(silent, asked);
        forge.stubFor(get(urlPathEqualTo("/repos/" + scope + "/pulls")).willReturn(okJson("[]")));
    }

    /** Stores that answer unless {@code silent} names them. Both calls are replaced, so none opens a connection. */
    static void silentStores(Set<UUID> silent, List<String> asked) {
        QuarkusMock.installMockForType(new BuildStoreHealth() {
            @Override public boolean isAnswering(UUID storeId, String runId) {
                asked.add(runId);
                return !silent.contains(storeId);
            }
            @Override public boolean hasCheckpoint(UUID storeId, String runId) {
                asked.add(runId);
                return !silent.contains(storeId);
            }
            @Override public void notAnswering(UUID storeId) {
                silent.add(storeId);
            }
        }, BuildStoreHealth.class);
    }

    @AfterEach
    void forgetTheStores() throws Exception {
        new SelectedStores(dataSource).clear();
    }

    UUID select(String path) throws SQLException {
        return new SelectedStores(dataSource).select(path);
    }

    void selectDisk() {
        new SelectedStores(dataSource).selectDisk();
    }

    RunCommand.ExecuteWorkRun dispatch(int number) throws Exception {
        String id = admit("autonomous", number);
        register(id);
        dispatcher.drain();
        return heldCommands.getLast();
    }

    String itemOf(RunCommand.ExecuteWorkRun command) {
        return command.work().workItemId();
    }

    void ready(RunCommand.ExecuteWorkRun command, HeldIn place) {
        saga.on(new RunResult.RunWorkReady(command.runId(), command.work(), HEAD, List.of("TEST-result"), Map.of("INPUT", 7L), 9)
                .withHeldIn(place));
    }

    /** A verified build that is in {@code store}. @return its delivery */
    UUID deliverable(RunCommand.ExecuteWorkRun command, UUID store) {
        ready(command, HeldIn.store(store));
        return verifyPassed(itemOf(command));
    }

    BuildStoreConnection opened(SealedBuildStore sent, String runId) throws Exception {
        return mapper.readValue(encryption.decryptString(sent.connection(), SealedBuildStore.aadForRun(runId)),
                BuildStoreConnection.class);
    }

    long effects(UUID attempt, String condition) throws Exception {
        return count("SELECT count(*) FROM work_delivery_effect WHERE attempt_id = ? AND " + condition, attempt);
    }

    /** What the item page says about the delivery of its first build. */
    void shownOnItem(RunCommand.ExecuteWorkRun command, String reason) {
        given().get("/api/work-items/" + itemOf(command)).then().statusCode(200)
                .body("builds[0].runId", equalTo(command.runId())).body("builds[0].deliveryReason", equalTo(reason));
    }

    List<AttentionView> bell() {
        return bell.collect().stream().filter(row -> BuildStoreAttentionRows.CODE.equals(row.code())).toList();
    }
}
