package dev.codespire.orchestrator.work;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.attention.AttentionView;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import dev.codespire.contract.store.BuildStoreConnection;
import dev.codespire.contract.store.HeldIn;
import dev.codespire.contract.store.SealedBuildStore;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.buildstore.BuildStoreHealth;
import dev.codespire.orchestrator.factory.FactoryRunProjection;
import dev.codespire.orchestrator.factory.RunLaunch;
import dev.codespire.orchestrator.factory.RunResultSaga;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A build that is in a build store: what is sent with it, how its delivery waits, and what keeps the store. */
@QuarkusTest
@TestSecurity(user = "TEST-delivery-admin", roles = {"spire-viewer", "spire-admin"})
class WorkBuildStoreIT extends WorkPreparedFixture {

    private static final String SETTING = SelectedStores.SETTING;
    private static final String SECRET_KEY = SelectedStores.SECRET_KEY;
    private static final String HEAD = "b".repeat(40);

    @Inject WorkDelivery delivery;
    @Inject RunResultSaga saga;
    @Inject FactoryRunProjection runs;
    @Inject WorkItemControl control;
    @Inject BuildStoreAttentionRows attention;
    @Inject EncryptionService encryption;

    private final List<RunCommand.PublishWorkRun> permits = new ArrayList<>();
    private final List<String> cancelled = new ArrayList<>();
    private final Set<UUID> silent = new HashSet<>();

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
        QuarkusMock.installMockForType(new BuildStoreHealth() {
            @Override public boolean isAnswering(UUID storeId, String runId) {
                return !silent.contains(storeId);
            }
            @Override public void notAnswering(UUID storeId) {
                silent.add(storeId);
            }
        }, BuildStoreHealth.class);
        forge.stubFor(get(urlPathEqualTo("/repos/" + scope + "/pulls")).willReturn(okJson("[]")));
    }

    @AfterEach
    void forgetTheStores() throws Exception {
        new SelectedStores(dataSource).clear();
    }

    private UUID select(String path) throws SQLException {
        return new SelectedStores(dataSource).select(path);
    }

    private void selectDisk() {
        new SelectedStores(dataSource).selectDisk();
    }

    private RunCommand.ExecuteWorkRun dispatch(int number) throws Exception {
        String id = admit("autonomous", number);
        register(id);
        dispatcher.drain();
        return heldCommands.getLast();
    }

    private String itemOf(RunCommand.ExecuteWorkRun command) {
        return command.work().workItemId();
    }

    private void ready(RunCommand.ExecuteWorkRun command, HeldIn place) {
        saga.on(new RunResult.RunWorkReady(command.runId(), command.work(), HEAD, List.of("TEST-result"), Map.of("INPUT", 7L), 9)
                .withHeldIn(place));
    }

    /** A verified build that is in {@code store}. @return its delivery */
    private UUID deliverable(RunCommand.ExecuteWorkRun command, UUID store) {
        ready(command, HeldIn.store(store));
        return verifyPassed(itemOf(command));
    }

    private BuildStoreConnection opened(SealedBuildStore sent, String runId) throws Exception {
        return mapper.readValue(encryption.decryptString(sent.connection(), SealedBuildStore.aadForRun(runId)),
                BuildStoreConnection.class);
    }

    private long effects(UUID attempt, String condition) throws Exception {
        return count("SELECT count(*) FROM work_delivery_effect WHERE attempt_id = ? AND " + condition, attempt);
    }

    private List<AttentionView> bell() throws SQLException {
        List<AttentionView> rows = new ArrayList<>();
        try (Connection c = dataSource.getConnection()) {
            attention.collect(c, rows);
        }
        return rows;
    }

    @Test
    void aBuildIsSentWithTheSelectedStoreAndRemembersThatItAsked() throws Exception {
        UUID store = select("a");

        RunCommand.ExecuteWorkRun command = dispatch(55);

        assertEquals(store, command.store().id());
        assertEquals(SECRET_KEY, opened(command.store(), command.runId()).secretKey());
        assertNull(command.startStore());
        assertFalse(command.toString().contains(SECRET_KEY));
        assertEquals(1, count("SELECT count(*) FROM factory_run WHERE run_id = ? AND asked_store_id = ?", command.runId(), store));
    }

    @Test
    void withDiskSelectedNothingIsSent() throws Exception {
        select("a");
        selectDisk();

        RunCommand.ExecuteWorkRun command = dispatch(55);

        assertNull(command.store());
        assertEquals(1, count("SELECT count(*) FROM factory_run WHERE run_id = ? AND asked_store_id IS NULL", command.runId()));
    }

    /** The check and the delivery need the store that has the build, whatever is selected by then. */
    @Test
    void aBuildIsReadFromTheStoreThatHasItAfterASwitch() throws Exception {
        UUID old = select("a");
        RunCommand.ExecuteWorkRun command = dispatch(55);
        UUID selected = select("b");
        assertNotEquals(old, selected);

        UUID attempt = deliverable(command, old);
        assertEquals(old, verifies.getLast().store().id());
        assertEquals("a", opened(verifies.getLast().store(), command.runId()).pathPrefix());
        delivery.advance(attempt);

        assertEquals(old, permits.getLast().store().id());
        assertEquals("a", opened(permits.getLast().store(), command.runId()).pathPrefix());
    }

    @Test
    void aBuildOnADiskIsCheckedAndDeliveredWithoutAStore() throws Exception {
        select("a");
        RunCommand.ExecuteWorkRun command = dispatch(55);
        ready(command, HeldIn.disk(HeldIn.NOT_SUPPORTED));

        UUID attempt = verifyPassed(itemOf(command));
        delivery.advance(attempt);

        assertNull(verifies.getLast().store());
        assertNull(permits.getLast().store());
        var publication = runs.find(command.runId()).orElseThrow().publication();
        assertEquals("DISK", publication.heldIn());
        assertEquals(HeldIn.NOT_SUPPORTED, publication.heldWhy());
    }

    /** An older run worker says nothing: the build is on its disk, and the page says that a store was asked for. */
    @Test
    void aReadyWithoutAPlaceMeansDisk() throws Exception {
        select("a");
        RunCommand.ExecuteWorkRun asked = dispatch(55);
        assertNull(runs.find(asked.runId()).orElseThrow().publication().heldIn(), "it is not finished");
        ready(asked, null);
        selectDisk();
        RunCommand.ExecuteWorkRun plain = dispatch(56);
        ready(plain, null);

        assertEquals("DISK", runs.find(asked.runId()).orElseThrow().publication().heldIn());
        assertEquals("not_said", runs.find(asked.runId()).orElseThrow().publication().heldWhy());
        assertEquals("DISK", runs.find(plain.runId()).orElseThrow().publication().heldIn());
        assertNull(runs.find(plain.runId()).orElseThrow().publication().heldWhy());
    }

    @Test
    void whileTheStoreIsSilentTheDeliveryWaitsAndGoesOnLater() throws Exception {
        UUID store = select("a");
        RunCommand.ExecuteWorkRun command = dispatch(55);
        UUID attempt = deliverable(command, store);
        silent.add(store);

        delivery.advance(attempt);
        delivery.advance(attempt);

        assertTrue(permits.isEmpty());
        assertTrue(cancelled.isEmpty());
        assertEquals(1, effects(attempt, "state = 'pending' AND reason = 'build_store_unavailable'"));
        assertEquals("active", store(command).workflowStatus());
        assertEquals("awaiting_delivery", runs.find(command.runId()).orElseThrow().status());
        assertEquals(List.of(store.toString()), bell().stream().map(AttentionView::subject).toList());

        silent.clear();
        delivery.advance(attempt);
        assertEquals(1, permits.size());
        assertEquals(1, bell().size(), "the run worker may have no answer either");
        saga.on(new RunResult.RunFinished(command.runId(), "refs/heads/" + command.execution().branch(), List.of("TEST-result"),
                List.of(), Map.of("INPUT", 7L), false, List.of()));
        delivery.advance(attempt);
        assertEquals(List.of(), bell());
        assertTrue(cancelled.isEmpty());
    }

    private dev.codespire.contract.work.WorkItemEvent store(RunCommand.ExecuteWorkRun command) {
        return store.load(itemOf(command));
    }

    @Test
    void whenOnlyTheRunWorkerHasNoAnswerItsPermitIsTakenBackAndNothingIsCancelled() throws Exception {
        UUID store = select("a");
        RunCommand.ExecuteWorkRun command = dispatch(55);
        UUID attempt = deliverable(command, store);
        delivery.advance(attempt);
        Instant first = permits.getLast().permit().issuedAt();

        saga.on(new RunWorkStoreUnavailable(command.runId(), attempt, first));

        assertEquals(1, effects(attempt, "state = 'pending' AND reason = 'build_store_unavailable'"));
        assertEquals(Set.of(store), silent, "this service does not send another permit at once");
        assertEquals("awaiting_delivery", runs.find(command.runId()).orElseThrow().status());
        assertEquals("active", store(command).workflowStatus());
        delivery.advance(attempt);
        assertEquals(1, permits.size());

        silent.clear();
        delivery.advance(attempt);
        assertEquals(2, permits.size());
        assertNotEquals(first, permits.getLast().permit().issuedAt());
        saga.on(new RunWorkStoreUnavailable(command.runId(), attempt, first));
        assertEquals(1, effects(attempt, "state = 'publishing'"), "a late message took back a newer permit");
        assertTrue(cancelled.isEmpty());
    }

    /** Otherwise a store that never comes back keeps the bell on for work that nobody wants. */
    @Test
    void aDeliveryOfAnItemThatWasTakenOverDoesNotWaitForTheStore() throws Exception {
        UUID store = select("a");
        RunCommand.ExecuteWorkRun command = dispatch(55);
        UUID attempt = deliverable(command, store);
        control.suspend(itemOf(command), "tracker", "TEST-takeover", "900123", null);
        execute("UPDATE work_delivery_effect SET state = 'pending', reason = NULL WHERE attempt_id = ?", attempt);
        silent.add(store);

        delivery.advance(attempt);

        assertEquals(1, effects(attempt, "state = 'refused'"));
        assertEquals(List.of(), bell());
    }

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
