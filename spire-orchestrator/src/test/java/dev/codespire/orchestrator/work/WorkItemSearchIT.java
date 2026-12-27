package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.worksource.TicketTitle;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.response.ValidatableResponse;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The search of the Work items list, over real encrypted titles and label names (artyomsv/code-spire#644). */
@QuarkusTest
@TestSecurity(user = "TEST-search-viewer", roles = "spire-viewer")
class WorkItemSearchIT extends WorkItemListFixture {
    @Inject
    WorkItemSearchSlots slots;
    @Inject
    EncryptionService encryption;

    @Test
    void aNumberAWordOfATitleAndALabelNameEachFindTheItem() throws Exception {
        String titled = titled(1, "active", "TEST rotate the signing key");
        String labelled = labelled(2, "TEST-other", "TEST-Customer reported");
        String plain = seed(source, 3, "active");

        found("TEST-3", plain);
        found("#TEST-3", plain);
        found("#");
        found("rotate", titled);
        found("SIGNING Key", titled);
        found("  rotate ", titled);
        found("test-cust", labelled);
        found("customer REPORTED", labelled);
        found("TEST-nowhere");
        found("test-", plain, labelled, titled);
    }

    /** As on the reviews list: a filter says how many rows it holds, whatever the search. */
    @Test
    void theFiltersStillApplyAndTheirCountsIgnoreTheSearch() throws Exception {
        UUID otherSource = addRepository();
        execute("UPDATE work_source SET enabled = true WHERE id = ?", otherSource);
        String active = titled(1, "active", "TEST same words");
        String waiting = titled(2, "awaiting_input", "TEST same words");
        titled(3, "active", "TEST something else");
        String elsewhere = seed(otherSource, 4, "active");
        observe(elsewhere, new TicketTitle("TEST title", null, Set.of("TEST-same words")));
        UUID otherRepository = sources.get(otherSource).orElseThrow().repositoryId();
        Map<String, Integer> counts = Map.of("all", 3, "active", 2, "awaiting_input", 1);

        search("same words").body("items.id", equalTo(List.of(waiting, active))).body("total", equalTo(2))
                .body("counts", equalTo(counts));
        post(Map.of("q", "same words", "repo", repository.toString(), "status", "active")).statusCode(200)
                .body("items.id", equalTo(List.of(active))).body("total", equalTo(1)).body("counts", equalTo(counts));
        post(Map.of("q", "same words", "repo", otherRepository.toString())).statusCode(200)
                .body("items.id", equalTo(List.of(elsewhere))).body("total", equalTo(1));
        post(Map.of("q", "same words", "repo", "TEST-unknown")).statusCode(200)
                .body("items", equalTo(List.of())).body("total", equalTo(0));
    }

    /** The list leaves such an item out, so the search, its total and the counts do too (artyomsv/code-spire#638). */
    @Test
    void anItemThatTheListLeavesOutIsNeitherFoundNorCounted() throws Exception {
        String listed = titled(1, "active", "TEST needle");
        String leftOut = titled(2, "active", "TEST needle");
        execute("UPDATE work_item SET left_out = true WHERE id = ?", leftOut);

        found("TEST-2");
        search("needle").body("items.id", equalTo(List.of(listed))).body("total", equalTo(1))
                .body("counts", equalTo(Map.of("all", 1, "active", 1)));
    }

    @Test
    void aSearchHasPagesOfItsOwn() throws Exception {
        String first = titled(1, "active", "TEST needle");
        titled(2, "active", "TEST hay");
        String second = titled(3, "active", "TEST needle");
        String third = titled(4, "active", "TEST needle");

        page("needle", 0).body("items.id", equalTo(List.of(third, second))).body("total", equalTo(3));
        page("needle", 2).body("items.id", equalTo(List.of(first))).body("total", equalTo(3));
        page("needle", 4).body("items", equalTo(List.of())).body("total", equalTo(3));
    }

    /** Each of them makes the list show the number alone, so the search must not say what the title was. */
    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE work_item SET title_refused_at = CASE WHEN ? THEN 'infinity'::timestamptz ELSE '-infinity' END WHERE source_id = ?",
            "UPDATE work_source SET titles_refused_at = CASE WHEN ? THEN 'infinity'::timestamptz ELSE '-infinity' END WHERE id = ?",
            "UPDATE work_source SET enabled = NOT ? WHERE id = ?"})
    void aHiddenTitleOrLabelIsNotFoundByItsWords(String hide) throws Exception {
        String item = seed(source, 1, "active");
        observe(item, new TicketTitle("TEST confidential plan", null, Set.of("TEST-embargo")));
        found("confidential", item);
        found("embargo", item);

        executeWith(hide, true, source);

        found("confidential");
        found("embargo");
        search("TEST-1").body("items.id", equalTo(List.of(item))).body("items[0].title", nullValue());

        executeWith(hide, false, source);

        found("confidential", item);
        found("embargo", item);
    }

    @Test
    void wildcardsAndExpressionsArePlainCharacters() throws Exception {
        String percent = titled(1, "active", "TEST 50% off");
        titled(2, "active", "TEST 50 items off");
        String underscore = titled(3, "active", "TEST a_b");
        titled(4, "active", "TEST axb");
        String slash = titled(5, "active", "TEST c\\d");

        found("50%", percent);
        found("50% off", percent);
        found("a_b", underscore);
        found("c\\d", slash);
        found("%", percent);
        found(".*");
        found("a.b");
    }

    /** One damaged row must not break the search of every other item. */
    @Test
    void whatCannotBeDecryptedIsPassedOver() throws Exception {
        String damagedTitle = titled(1, "active", "TEST needle");
        String damagedLabels = labelled(2, "TEST-needle");
        String whole = titled(3, "active", "TEST needle");
        execute("UPDATE work_item SET title = decode('00', 'hex') WHERE id = ?", damagedTitle);
        execute("UPDATE work_item SET labels = decode('00', 'hex') WHERE id = ?", damagedLabels);

        found("needle", whole);
    }

    /** The words can bring such an item beside whole ones. It keeps its place, so the total and the pages stay true. */
    @Test
    void anItemWhoseHistoryCannotBeReadIsShownByItsRowAlone() throws Exception {
        String oldest = titled(1, "active", "TEST needle");
        String damaged = titled(2, "suspended", "TEST needle");
        String empty = titled(3, "active", "TEST needle");
        String newest = titled(4, "active", "TEST needle");
        execute("UPDATE event_log SET payload = decode('00', 'hex') WHERE stream_id = ?", damaged);
        // Its outbox rows reference its events, so they go first.
        execute("DELETE FROM work_item_outbox WHERE work_item_id = ?", empty);
        execute("DELETE FROM event_log WHERE stream_id = ?", empty);

        found("needle", newest, empty, damaged, oldest);
        page("needle", 0).body("items.id", equalTo(List.of(newest, empty))).body("total", equalTo(4))
                .body("items.reason", equalTo(List.of("TEST-list", "history_unreadable")));
        page("needle", 2).body("items.id", equalTo(List.of(damaged, oldest))).body("total", equalTo(4))
                .body("items.reason", equalTo(List.of("history_unreadable", "TEST-list")));
        search("TEST-2").body("total", equalTo(1)).body("items[0].id", equalTo(damaged))
                .body("items[0].issueKey", equalTo("TEST-2")).body("items[0].title", equalTo("TEST needle"))
                .body("items[0].repository", equalTo(sources.get(source).orElseThrow().repository().full()))
                .body("items[0].workflowStatus", equalTo("suspended")).body("items[0].revision", equalTo(1))
                .body("items[0].events", equalTo(List.of())).body("items[0].gate", nullValue()).body("items[0].maxRepairs", nullValue());
    }

    /** Such an event can be read, and only the view needs what it lacks. */
    @ParameterizedTest
    @ValueSource(strings = {"policy", "issue", "issue.issueKey", "issue.link", "sourceId", "repositoryId", "generation", "phase", "workflowStatus", "reason"})
    void anItemWhoseEventLacksAFieldIsShownByItsRowAlone(String field) throws Exception {
        String oldest = titled(1, "active", "TEST needle");
        String damaged = titled(2, "suspended", "TEST needle");
        String newest = titled(3, "active", "TEST needle");
        dropFromEvent(damaged, field);

        search("needle").body("items.id", equalTo(List.of(newest, damaged, oldest))).body("total", equalTo(3))
                .body("items.reason", equalTo(List.of("TEST-list", "history_unreadable", "TEST-list")))
                .body("items[1].issueKey", equalTo("TEST-2")).body("items[1].title", equalTo("TEST needle"))
                .body("items[1].workflowStatus", equalTo("suspended")).body("items[1].phase", equalTo("spec"))
                .body("items[1].repositoryId", equalTo(repository.toString()));
    }

    /** Stores the item's one event again without {@code field}; a dot leads into a nested object. */
    private void dropFromEvent(String id, String field) throws Exception {
        try (Connection c = dataSource.getConnection();
             PreparedStatement read = c.prepareStatement("SELECT payload FROM event_log WHERE stream_id = ?")) {
            read.setString(1, id);
            try (ResultSet rs = read.executeQuery()) {
                assertTrue(rs.next());
                ObjectNode event = (ObjectNode) mapper.readTree(encryption.decrypt(rs.getBytes(1), id));
                int dot = field.indexOf('.');
                ObjectNode holder = dot < 0 ? event : (ObjectNode) event.get(field.substring(0, dot));
                assertNotNull(holder.remove(field.substring(dot + 1)));
                executeWith("UPDATE event_log SET payload = ? WHERE stream_id = ?", encryption.encrypt(mapper.writeValueAsBytes(event), id), id);
            }
        }
    }

    @Test
    void tooManySearchesAtOnceAreRefusedForNowAndThePlainListIsNot() throws Exception {
        String item = seed(source, 1, "active");
        CountDownLatch running = new CountDownLatch(WorkItemSearchSlots.SEARCHES);
        CountDownLatch end = new CountDownLatch(1);
        try {
            for (int n = 0; n < WorkItemSearchSlots.SEARCHES; n++) Thread.ofPlatform().daemon().start(() -> slots.run(() -> {
                running.countDown();
                return ended(end);
            }));
            assertTrue(running.await(10, TimeUnit.SECONDS));

            search("TEST-1", 503).header("Retry-After", "3").body(equalTo(WorkItemSearchSlots.BUSY));
            given().get("/api/work-items?repo=" + repository).then().statusCode(200).body("items.id", equalTo(List.of(item)));
        } finally {
            end.countDown();
        }

        found("TEST-1", item);
    }

    private static boolean ended(CountDownLatch end) {
        try {
            return end.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException stopping) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @Test
    @TestSecurity(user = "TEST-search-nobody", roles = "TEST-no-role")
    void aSearchNeedsTheRoleOfTheList() {
        search("TEST-1", 403);
    }

    @Test
    void aSearchWithoutABodyIsRefused() {
        given().contentType("application/json").post("/api/work-items/search").then().statusCode(400);
    }

    @Test
    void aLongSearchIsRefusedWithoutRepeatingIt() {
        String longest = "x".repeat(200);

        found(longest);
        search(longest + "x", 400).body(not(containsString("xxx")));
    }

    @Test
    void aBlankSearchIsNone() throws Exception {
        String item = seed(source, 1, "active");

        found("  ", item);
    }

    private String titled(int number, String status, String title) throws SQLException {
        String id = seed(source, number, status);
        observe(id, new TicketTitle(title, null));
        return id;
    }

    private String labelled(int number, String... names) throws SQLException {
        String id = seed(source, number, "active");
        observe(id, new TicketTitle("TEST title", null, Set.of(names)));
        return id;
    }

    private void observe(String id, TicketTitle ticket) throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            titles.refresh(c, id, ticket.startedAt(Instant.now()));
        }
    }

    private void found(String words, String... ids) {
        search(words).body("items.id", equalTo(List.of(ids))).body("total", equalTo(ids.length));
    }

    private ValidatableResponse search(String words) {
        return search(words, 200);
    }

    private ValidatableResponse search(String words, int status) {
        return post(Map.of("q", words, "repo", repository.toString())).statusCode(status);
    }

    private ValidatableResponse page(String words, int offset) {
        return post(Map.of("q", words, "repo", repository.toString(), "offset", offset, "limit", 2)).statusCode(200);
    }

    private static ValidatableResponse post(Map<String, Object> search) {
        return given().contentType("application/json").body(search).post("/api/work-items/search").then();
    }
}
