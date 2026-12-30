package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.event.WorkItemIds;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.worksource.WorkIssueRef;
import io.quarkus.narayana.jta.QuarkusTransaction;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import static com.github.tomakehurst.wiremock.client.WireMock.*;

/** A TEST forge that lists tickets page by page, and what a scan of it asked and recorded. */
abstract class WorkScanFixture extends WorkFixture {
    private static final String LISTED = "/issues?state=open&sort=created&direction=asc&per_page=100&page=";

    String list(int page) { return "/repos/" + scope + LISTED + page; }

    String path(int number) { return "/repos/" + scope + "/issues/" + number; }

    /** A labelled ticket the forge answers for, with its label event; {@link #cleanWork} removes its item. */
    ObjectNode labelled(int number) {
        ObjectNode ticket = ticket().put("id", 50000 + number).put("number", number)
                .put("html_url", forge.baseUrl() + "/" + scope + "/issues/" + number);
        extraItems.add(id(number));
        answers(number, ticket);
        ObjectNode event = mapper.createObjectNode().put("id", 100 + number).put("event", "labeled").put("created_at", "2026-09-13T12:00:00Z");
        event.putObject("label").put("name", LABEL);
        event.putObject("actor").put("id", 900123);
        forge.stubFor(get(urlEqualTo(path(number) + "/timeline?per_page=100&page=1"))
                .willReturn(okJson(mapper.createArrayNode().add(event).toString())));
        return ticket;
    }

    void answers(int number, ObjectNode ticket) {
        forge.stubFor(get(urlEqualTo(path(number))).willReturn(okJson(ticket.toString())));
    }

    String id(int number) {
        WorkSourceRegistry.Source registered = sources.get(source).orElseThrow();
        WorkIssueRef ref = new WorkIssueRef(registered.type(), registered.origin(), registered.projectId(), Integer.toString(50000 + number));
        return WorkItemIds.of(registered.scm(), registered.forgeOrigin(), registered.repository(), ref);
    }

    void lists(ObjectNode... tickets) {
        forge.stubFor(get(urlEqualTo(list(1))).willReturn(okJson(array(tickets).toString())));
    }

    /** What the forge lists when it is asked for changes only. */
    void listsChanged(ObjectNode... tickets) {
        forge.stubFor(get(urlPathEqualTo("/repos/" + scope + "/issues")).withQueryParam("state", equalTo("all"))
                .withQueryParam("since", matching(".+"))
                .willReturn(okJson(array(tickets).toString())));
    }

    ArrayNode array(ObjectNode... tickets) {
        ArrayNode rows = mapper.createArrayNode();
        for (ObjectNode ticket : tickets) rows.add(ticket);
        return rows;
    }

    int reads(String url) { return forge.findAll(getRequestedFor(urlEqualTo(url))).size(); }

    Instant time(String column) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("SELECT " + column + " FROM work_source WHERE id=?")) {
            ps.setObject(1, source);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                Timestamp value = rs.getTimestamp(1);
                return value == null ? null : value.toInstant();
            }
        }
    }

    void stop(String id) {
        QuarkusTransaction.requiringNew().run(() -> {
            try (Connection c = dataSource.getConnection()) {
                WorkItemEvent item = store.load(id);
                store.appendDecision(c, store.history(id), WorkItemLifecycle.state(item, "awaiting_input", WorkRateWait.REASON,
                        "AUTHORITY_UNAVAILABLE", item.gate(), item.progress()), "TEST-stopped");
            } catch (Exception failure) { throw new IllegalStateException(failure); }
        });
    }

    /** What the forge answers for page {@code number}, with a link to the next one. */
    void listsWithNext(int number, ObjectNode... tickets) {
        forge.stubFor(get(urlEqualTo(list(number))).willReturn(okJson(array(tickets).toString())
                .withHeader("Link", "<" + forge.baseUrl() + list(number + 1) + ">; rel=\"next\"")));
    }
}
