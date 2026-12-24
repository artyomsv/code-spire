package dev.codespire.orchestrator.work;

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

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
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

    /** The title as a read of the ticket gave it, {@code minutes} after its first change. */
    static TicketTitle seen(String text, int minutes) {
        return new TicketTitle(text, CHANGED.plus(Duration.ofMinutes(minutes)));
    }

    ObjectNode discoverIdle() {
        ObjectNode idle = ticket();
        idle.putArray("labels");
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(idle.toString())));
        scan(idle);
        assertEquals("not_eligible", store.load(itemId).workflowStatus());
        return idle;
    }

    /** One whole scan of a list that holds only this ticket; the requests of earlier scans are forgotten first. */
    void scan(ObjectNode listed) {
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/issues?state=open&sort=created&direction=asc&per_page=100&page=1"))
                .willReturn(okJson(mapper.createArrayNode().add(listed).toString())));
        forge.resetRequests();
        assertTrue(scanner.scan(source));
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
