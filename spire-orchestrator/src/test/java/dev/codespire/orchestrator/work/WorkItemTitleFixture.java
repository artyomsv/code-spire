package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.worksource.TicketTitle;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Scans of one ticket, and what its work item keeps of the title. */
abstract class WorkItemTitleFixture extends WorkFixture {
    static final Duration QUIET = Duration.ofMillis(300);
    static final String TITLE = "TEST-remote-title-secret";
    static final String RENAMED = "TEST-renamed-title-secret";
    /** The time of the last change of {@link #ticket()}. */
    static final Instant CHANGED = Instant.parse("2026-09-13T12:00:00Z");

    @Inject
    EncryptionService encryption;

    /** The title as a read of the ticket that began now gave it, {@code minutes} after its first change. */
    static TicketTitle seen(String text, int minutes) {
        return new TicketTitle(text, CHANGED.plus(Duration.ofMinutes(minutes))).startedAt(Instant.now());
    }

    /**
     * An item that is in the lists and whose ticket has no factory label now: somebody who is not allowed set one, and it was
     * removed. A ticket that never had one gets no item (artyomsv/code-spire#638). The next pass is a full one.
     */
    ObjectNode discoverIdle() throws SQLException {
        audit("900999");
        scan(ticket());
        ObjectNode idle = unlabelled();
        scan(idle);
        audit("900123");
        assertEquals("not_eligible", store.load(itemId).workflowStatus());
        assertEquals(0, count("SELECT count(*) FROM work_item WHERE id=? AND left_out", itemId));
        expectFullPass();
        return idle;
    }

    /** An item of a ticket that never had a factory label. A scan does not read that ticket, so only the list has its title. */
    ObjectNode discoverLeftOut() throws SQLException {
        legacyIdle(issue);
        ObjectNode idle = unlabelled();
        scan(idle);
        assertEquals(1, count("SELECT count(*) FROM work_item WHERE id=? AND left_out", itemId));
        assertEquals(TITLE, title());
        expectFullPass();
        return idle;
    }

    private ObjectNode unlabelled() {
        ObjectNode idle = ticket();
        idle.putArray("labels");
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(idle.toString())));
        return idle;
    }

    /** One whole scan of a list that holds only this ticket; the requests of earlier scans are forgotten first. */
    void scan(ObjectNode listed) {
        lists(mapper.createArrayNode().add(listed));
        forge.resetRequests();
        assertTrue(scanner.scan(source));
    }

    /** What the first page of a pass names, of a full one and of one that asks for changes. */
    void lists(ArrayNode tickets) {
        forge.stubFor(get(urlPathEqualTo("/repos/" + scope + "/issues")).withQueryParam("page", equalTo("1"))
                .willReturn(okJson(tickets.toString())));
    }

    /** A session of its own that sees the application's tables and never waits long for a lock. */
    static Connection session(String name) throws SQLException {
        Connection c = NoticeTap.connect(name);
        try (Statement statement = c.createStatement()) {
            statement.execute("SET search_path TO orchestrator");
            statement.execute("SET lock_timeout TO '2s'");
        }
        return c;
    }

    String title() throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            return titles.read(c, List.of(itemId)).get(itemId);
        }
    }

    byte[] ciphertext() throws SQLException {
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
