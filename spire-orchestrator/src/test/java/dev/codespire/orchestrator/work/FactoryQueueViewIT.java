package dev.codespire.orchestrator.work;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;

import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.response.ValidatableResponse;
import java.sql.Connection;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** What the endpoints say about the queue, on the real tables. */
@QuarkusTest
@TestSecurity(user = "TEST-queue-viewer", roles = "spire-viewer")
class FactoryQueueViewIT extends FactoryQueueFixture {

    private static final String QUEUE = "/api/factory-queue";

    private ValidatableResponse read(String url) {
        return given().get(url).then().statusCode(200);
    }

    private ValidatableResponse detail(String id) {
        return read("/api/work-items/" + id);
    }

    private void placeOf(String id, int position, String reason) {
        detail(id).body("queue.position", equalTo(position)).body("queue.waiting", equalTo(3)).body("queue.reason", equalTo(reason));
    }

    /** The position of every item in this test's repository, collected from pages of two. */
    private Map<String, Integer> placesOfThePages() {
        Map<String, Integer> places = new HashMap<>();
        for (int offset = 0; offset < items.size(); offset += 2) {
            ValidatableResponse page = read("/api/work-items?limit=2&offset=" + offset + "&repo=" + repository);
            page.extract().jsonPath().<Map<String, Object>>getList("items").forEach(row -> places.put((String) row.get("id"), positionIn(row)));
        }
        return places;
    }

    /** Null for an item that does not wait. */
    private static Integer positionIn(Map<String, Object> row) {
        return row.get("queue") instanceof Map<?, ?> place ? (Integer) place.get("position") : null;
    }

    @Test
    void everyPageAndTheDetailSayThePlaceInTheWholeLine() throws Exception {
        workerWithSlots(1);
        buildsWait(4);
        queue.pass();

        Map<String, Integer> expected = new HashMap<>();
        expected.put(items.get(0), null);
        expected.put(items.get(1), 1);
        expected.put(items.get(2), 2);
        expected.put(items.get(3), 3);
        assertEquals(expected, placesOfThePages());
        detail(items.get(0)).body("queue", nullValue());
        placeOf(items.get(2), 2, "waiting_for_slot");
        placeOf(items.get(3), 3, "waiting_for_slot");

        FactorySlots.Usage usage = factorySlots.usage();
        read(QUEUE).body("slots", equalTo((int) usage.capacity())).body("inUse", equalTo(usage.inUse()))
                .body("waiting", equalTo(3)).body("workers.arm", contains("DOCKER"))
                .body("workers.slots", contains((int) usage.capacity()));
    }

    @Test
    void aSilentWorkerIsTheReasonAndIsNotListed() throws Exception {
        workerWithSlots(1);
        buildsWait(3);
        executeWith("UPDATE run_worker SET seen_at=now()-interval '60 seconds'");
        read(QUEUE).body("workers", hasSize(1));

        executeWith("UPDATE run_worker SET seen_at=now()-interval '91 seconds'");

        placeOf(items.getFirst(), 1, "no_run_worker");
        read(QUEUE).body("slots", equalTo(0)).body("waiting", equalTo(3)).body("workers", hasSize(0));
    }

    @Test
    void whenNoWorkerEverReportedNobodyWaitsForASlot() throws Exception {
        executeWith("DELETE FROM run_worker");
        buildsWait(1);

        detail(items.getFirst()).body("queue", nullValue());
        read(QUEUE).body("slots", nullValue()).body("waiting", equalTo(1)).body("workers", hasSize(0));
    }

    /** One read for the page: a read for each row would order the whole queue fifty times. */
    @Test
    void aListReadsTheQueueOnce() throws Exception {
        buildsWait(3);
        AtomicInteger reads = new AtomicInteger();
        QuarkusMock.installMockForType(new FactoryQueueView() {
            // The only method that the item reads call; the injected fields stay empty.
            @Override
            public Found findIn(Connection c) {
                reads.incrementAndGet();
                return new Found(new FactorySlots.Usage(true, 1, 1, Map.of(), Instant.EPOCH), List.of());
            }
        }, FactoryQueueView.class);

        read("/api/work-items?repo=" + repository).body("items", hasSize(3));

        assertEquals(1, reads.get());
    }

    /** An id that is no work-item id, and one that no item has. */
    @ParameterizedTest
    @ValueSource(strings = {"TEST-not-an-id", "work-v1-0000000000000000000000000000000000000000000000000000000000000000"})
    void anItemThatDoesNotExistIsNotFound(String id) {
        given().get("/api/work-items/" + id).then().statusCode(404);
        given().get("/api/work-items/" + id + "/tracker").then().statusCode(404);
    }

    @Test
    @TestSecurity(user = "TEST-queue-admin", roles = "spire-admin")
    void anAdministratorReadsTheQueue() {
        read(QUEUE);
    }

    @Test
    @TestSecurity(user = "TEST-nobody", roles = "TEST-other-role")
    void anotherRoleIsRefused() {
        given().get(QUEUE).then().statusCode(403);
    }
}
