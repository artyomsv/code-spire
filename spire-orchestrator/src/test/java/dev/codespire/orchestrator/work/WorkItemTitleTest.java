package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.encryption.EncryptionService;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.*;

/** The ticket title on its work item (artyomsv/code-spire#643): encrypted, written by an observation, read by the screens. */
@QuarkusTest
@TestSecurity(user = "TEST-title-viewer", roles = "spire-viewer")
class WorkItemTitleTest extends WorkFixture {
    private static final Duration QUIET = Duration.ofMillis(300);
    private static final String TITLE = "TEST-remote-title-secret";
    private static final String RENAMED = "TEST-renamed-title-secret";

    @Inject
    EncryptionService encryption;

    @Test
    void aScanStoresTheTitleEncryptedForItsRowAndColumn() throws Exception {
        scan(ticket());

        byte[] stored = ciphertext();
        assertNotNull(stored);
        assertFalse(new String(stored, StandardCharsets.ISO_8859_1).contains(TITLE));
        assertEquals(TITLE, new String(encryption.decrypt(stored, "work-item:" + itemId + ":title"), StandardCharsets.UTF_8));
        assertThrows(IllegalStateException.class, () -> encryption.decrypt(stored, itemId), "bound to the column");
        assertThrows(IllegalStateException.class, () -> encryption.decrypt(stored, "work-item:TEST-other:title"), "bound to the row");
    }

    @Test
    void aSignedLabelDeliveryStoresTheTitle() throws Exception {
        intake.accept(signed("900123"));

        assertEquals(TITLE, title());
    }

    /** An idle ticket is not read by itself, so the list is all that can say it was renamed. */
    @Test
    void aRenamedIdleTicketGetsItsTitleFromTheListAlone() throws Exception {
        ObjectNode idle = discoverIdle();
        assertEquals(TITLE, title());
        int events = store.history(itemId).size();
        try (NoticeTap tap = NoticeTap.listen()) {
            tap.drain(QUIET);
            scan(idle.deepCopy().put("title", RENAMED));
            assertTrue(tap.drain(QUIET).contains(itemId), "the open screens must read the new title");
        }

        assertEquals(RENAMED, title());
        assertEquals(0, forge.findAll(getRequestedFor(urlEqualTo(path))).size());
        assertEquals(events, store.history(itemId).size(), "a title is no workflow fact");
    }

    @Test
    void anUnchangedTitleIsNotWrittenAgain() throws Exception {
        ObjectNode idle = discoverIdle();
        byte[] first = ciphertext();
        try (NoticeTap tap = NoticeTap.listen()) {
            tap.drain(QUIET);
            scan(idle);
            assertFalse(tap.drain(QUIET).contains(itemId), "an unchanged title sends no notice");
        }
        assertArrayEquals(first, ciphertext(), "encrypting again would give other bytes");
    }

    /** The list has the old title and no labels, so the ticket itself is read, and only that read has the new title. */
    @Test
    void aReadTicketRefreshesTheTitleWhenNothingIsDecided() throws Exception {
        ObjectNode idle = discoverIdle();
        int events = store.history(itemId).size();
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(idle.deepCopy().put("title", RENAMED).toString())));
        ObjectNode unlabelled = idle.deepCopy();
        unlabelled.remove("labels");

        scan(unlabelled);

        assertEquals(RENAMED, title());
        assertEquals(events, store.history(itemId).size());
    }

    @Test
    void aBlankTitleKeepsTheStoredOne() throws Exception {
        ObjectNode idle = discoverIdle();

        scan(idle.deepCopy().put("title", " "));

        assertEquals(TITLE, title());
    }

    @Test
    void theListAndTheDetailGiveTheTitleWithoutATrackerRead() {
        scan(ticket());
        forge.resetRequests();

        given().get("/api/work-items?repo=" + repository).then().statusCode(200).body("items.title", equalTo(List.of(TITLE)));
        given().get("/api/work-items/" + itemId).then().statusCode(200).body("title", equalTo(TITLE));

        assertEquals(List.of(), forge.getAllServeEvents());
    }

    @Test
    void aTitleThatCannotBeDecryptedIsLeftOutAndTheNextScanRepairsIt() throws Exception {
        ObjectNode idle = discoverIdle();
        execute("UPDATE work_item SET title=decode('00','hex') WHERE id=?", itemId);

        given().get("/api/work-items?repo=" + repository).then().statusCode(200)
                .body("items.id", equalTo(List.of(itemId))).body("items[0].title", nullValue())
                .body("items[0].issueKey", equalTo("42"));
        given().get("/api/work-items/" + itemId).then().statusCode(200).body("title", nullValue());

        scan(idle);
        assertEquals(TITLE, title());
    }

    /** The scan holds the source's lock here, and the holder of the row may wait for that lock. */
    @Test
    void aRowThatAnotherTransactionHoldsIsLeftForTheNextObservation() throws Exception {
        discoverIdle();
        try (Connection holder = NoticeTap.connect("spire-title-holder"); Connection c = NoticeTap.connect("spire-title-writer")) {
            holder.setAutoCommit(false);
            try (PreparedStatement ps = holder.prepareStatement(
                    "SELECT id FROM orchestrator.work_item WHERE id=? FOR UPDATE")) {
                ps.setString(1, itemId);
                ps.executeQuery();
            }
            try (var statement = c.createStatement()) {
                statement.execute("SET search_path TO orchestrator");
                statement.execute("SET lock_timeout TO '2s'");
            }
            titles.refresh(c, Map.of(itemId, RENAMED));
            assertEquals(TITLE, title());

            holder.rollback();
            titles.refresh(c, Map.of(itemId, RENAMED));
            assertEquals(RENAMED, title());
        }
    }

    private ObjectNode discoverIdle() {
        ObjectNode idle = ticket();
        idle.putArray("labels");
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(idle.toString())));
        scan(idle);
        assertEquals("not_eligible", store.load(itemId).workflowStatus());
        return idle;
    }

    /** One whole scan of a list that holds only this ticket; the requests of earlier scans are forgotten first. */
    private void scan(ObjectNode listed) {
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/issues?state=open&sort=created&direction=asc&per_page=100&page=1"))
                .willReturn(okJson(mapper.createArrayNode().add(listed).toString())));
        forge.resetRequests();
        assertTrue(scanner.scan(source));
    }

    private String title() throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            return titles.read(c, List.of(itemId)).get(itemId);
        }
    }

    private byte[] ciphertext() throws SQLException {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT title FROM work_item WHERE id=?")) {
            ps.setString(1, itemId);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getBytes(1);
            }
        }
    }
}
