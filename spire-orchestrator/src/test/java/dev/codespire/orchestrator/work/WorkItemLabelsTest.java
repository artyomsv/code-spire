package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.worksource.TicketTitle;
import io.quarkus.test.junit.QuarkusTest;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.*;

/** The names of a ticket's labels on its work item (artyomsv/code-spire#644): all of them, encrypted, kept like the title. */
@QuarkusTest
class WorkItemLabelsTest extends WorkItemTitleFixture {
    /** No policy names it, so no event has it. */
    private static final String UNMAPPED = "TEST-customer-reported";

    @Test
    void aScanStoresEveryLabelNameEncryptedForItsRowAndColumn() throws Exception {
        ObjectNode ticket = labelled(ticket(), LABEL, UNMAPPED);
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(ticket.toString())));

        scan(ticket);

        assertEquals(Set.of(LABEL, UNMAPPED), labels());
        byte[] stored = labelBytes();
        assertFalse(new String(stored, StandardCharsets.ISO_8859_1).contains(UNMAPPED));
        assertTrue(new String(encryption.decrypt(stored, "work-item:" + itemId + ":labels"), StandardCharsets.UTF_8).contains(UNMAPPED));
        assertThrows(IllegalStateException.class, () -> encryption.decrypt(stored, "work-item:" + itemId + ":title"), "bound to the column");
        assertThrows(IllegalStateException.class, () -> encryption.decrypt(stored, "work-item:TEST-other:labels"), "bound to the row");
    }

    /** The scan does not read a ticket that never had a factory label, so the list is all that has its labels. */
    @Test
    void anIdleTicketGetsItsLabelsFromTheListAlone() throws Exception {
        ObjectNode idle = discoverLeftOut();
        assertEquals(Set.of(), labels());
        byte[] title = ciphertext();
        int events = store.history(itemId).size();
        try (NoticeTap tap = NoticeTap.listen()) {
            tap.drain(QUIET);
            scan(labelled(idle.deepCopy(), UNMAPPED));
            assertTrue(tap.drain(QUIET).contains(itemId));
        }

        assertEquals(Set.of(UNMAPPED), labels());
        assertArrayEquals(title, ciphertext(), "the title did not change");
        assertEquals(0, forge.findAll(getRequestedFor(urlEqualTo(path))).size());
        assertEquals(events, store.history(itemId).size(), "a label that no policy names is no workflow fact");

        scan(idle);
        assertEquals(Set.of(), labels(), "a removed label is gone");
    }

    @Test
    void unchangedLabelsAreNotWrittenAgain() throws Exception {
        ObjectNode idle = labelled(discoverLeftOut().deepCopy(), UNMAPPED, "TEST-second");
        scan(idle);
        byte[] first = labelBytes();
        try (NoticeTap tap = NoticeTap.listen()) {
            tap.drain(QUIET);
            scan(labelled(idle.deepCopy(), "TEST-second", UNMAPPED));
            assertFalse(tap.drain(QUIET).contains(itemId), "unchanged labels send no notice");
        }
        assertArrayEquals(first, labelBytes(), "encrypting again would give other bytes");
    }

    /** The list does not give the labels, so the ticket is read, and that read has them, also for an item that the lists leave out. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aListWithoutLabelsLeavesThemToTheReadOfTheTicket(boolean leftOut) throws Exception {
        ObjectNode idle = leftOut ? discoverLeftOut() : discoverIdle();
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(labelled(idle.deepCopy(), UNMAPPED).toString())));
        ObjectNode unlabelled = idle.deepCopy();
        unlabelled.remove("labels");

        scan(unlabelled);

        assertEquals(Set.of(UNMAPPED), labels());
    }

    /** An incomplete list says nothing about the labels, and a late read says what they were. */
    @Test
    void neitherAnIncompleteNorALateReadReplacesTheLabels() throws Exception {
        discoverIdle();
        observe(seen(TITLE, 10).labelled(Set.of(UNMAPPED)));

        observe(seen(RENAMED, 20));
        assertEquals(RENAMED, title());
        assertEquals(Set.of(UNMAPPED), labels());

        observe(seen(TITLE, 5).labelled(Set.of("TEST-late")));
        assertEquals(Set.of(UNMAPPED), labels());
    }

    @Test
    void labelsThatCannotBeReadAreLeftOutAndTheNextScanRepairsThem() throws Exception {
        ObjectNode idle = labelled(discoverLeftOut().deepCopy(), UNMAPPED);
        scan(idle);
        execute("UPDATE work_item SET labels=decode('00','hex') WHERE id=?", itemId);
        assertNull(labels());
        assertEquals(TITLE, title());

        scan(idle);

        assertEquals(Set.of(UNMAPPED), labels());
    }

    private static ObjectNode labelled(ObjectNode ticket, String... names) {
        ArrayNode labels = ticket.putArray("labels");
        for (String name : names) labels.addObject().put("name", name);
        return ticket;
    }

    private void observe(TicketTitle ticket) throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            titles.refresh(c, itemId, ticket);
        }
    }

    private Set<String> labels() throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            return titles.labels(c, List.of(itemId)).get(itemId);
        }
    }

    private byte[] labelBytes() throws SQLException {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT labels FROM work_item WHERE id=?")) {
            ps.setString(1, itemId);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getBytes(1);
            }
        }
    }
}
