package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.orchestrator.web.ListPage;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** Items of tickets that never had a factory label leave the lists, and nothing that has work does (artyomsv/code-spire#638). */
@QuarkusTest
@TestSecurity(user = "TEST-operator", roles = "spire-admin")
class WorkIdleItemsTest extends WorkFixture {
    private static final String LEFT_OUT = "SELECT count(*) FROM work_item WHERE id=? AND left_out";

    private void fullPassOver(ObjectNode... tickets) throws Exception {
        var rows = mapper.createArrayNode();
        for (ObjectNode ticket : tickets) rows.add(ticket);
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/issues?state=open&sort=created&direction=asc&per_page=100&page=1"))
                .willReturn(okJson(rows.toString())));
        expectFullPass();
        assertTrue(scanner.scan(source));
    }

    private ObjectNode unlabelled() {
        ObjectNode ticket = ticket();
        ticket.putArray("labels");
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(ticket.toString())));
        return ticket;
    }

    private ListPage<WorkItemResource.View> listed(String status) {
        WorkItemListParams params = new WorkItemListParams();
        params.status = status;
        params.offset = "0";
        params.limit = "200";
        params.repo = repository.toString();
        return resource.list(params);
    }

    /** Its ticket may be closed, so the pass does not wait for the list to name it. */
    @Test
    void anUntouchedItemLeavesTheListAndKeepsItsHistory() throws Exception {
        legacyIdle(issue);
        assertEquals(1, listed("not_eligible").total());

        fullPassOver();

        assertEquals(1, count(LEFT_OUT, itemId));
        assertEquals(0, listed("not_eligible").total());
        assertEquals(Map.of("all", 0L), listed(null).counts());
        assertEquals(1, store.history(itemId).size());
        assertEquals(itemId, resource.get(itemId).id(), "its page still opens");
    }

    @Test
    void anItemThatLeftIsNotReadAgainAndALabelBringsItBack() throws Exception {
        legacyIdle(issue);
        ObjectNode idle = unlabelled();
        fullPassOver(idle);
        forge.verify(0, getRequestedFor(urlEqualTo(path)));

        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(ticket().toString())));
        fullPassOver(ticket());

        assertEquals(0, count(LEFT_OUT, itemId));
        assertEquals(profile, store.load(itemId).policy().selected().id());
        assertEquals(1, listed(null).total());
    }

    @ParameterizedTest
    @ValueSource(strings = {"slot", "gate", "phase attempt", "artifact", "generation"})
    void anItemWithAnySignOfWorkStays(String sign) throws Exception {
        legacyIdle(issue);
        switch (sign) {
            case "slot" -> execute("UPDATE work_item SET slot_reserved=true WHERE id=?", itemId);
            case "gate" -> executeWith("INSERT INTO work_item_gate(id,work_item_id,generation,phase,state) VALUES (?,?,1,'TEST-phase','REJECTED')",
                    UUID.randomUUID(), itemId);
            case "phase attempt" -> executeWith("INSERT INTO work_phase_attempt(id,work_item_id,generation,phase,state,started_at)"
                    + " VALUES (?,?,1,'spec','completed',now())",
                    UUID.randomUUID(), itemId);
            case "artifact" -> executeWith("INSERT INTO work_item_artifact(id,work_item_id,kind,body,sha256) VALUES (?,?,'SPEC',?,?)",
                    UUID.randomUUID(), itemId, new byte[]{1}, "a".repeat(64));
            case "generation" -> execute("UPDATE work_item SET generation=2 WHERE id=?", itemId);
            default -> throw new IllegalArgumentException(sign);
        }

        fullPassOver();

        assertEquals(0, count(LEFT_OUT, itemId), sign);
    }

    /** The rows show nothing; only its history says that this item was once selected. */
    @Test
    void anItemWhoseLabelWasRemovedStays() throws Exception {
        intake.accept(signed("900123"));
        fullPassOver(unlabelled());
        executeWith("UPDATE work_item SET workflow_status='not_eligible',profile_id=NULL,profile_version=NULL WHERE id=?", itemId);

        fullPassOver();

        assertEquals(0, count(LEFT_OUT, itemId));
    }

    @Test
    void anItemWhoseHistoryCannotBeReadStays() throws Exception {
        legacyIdle(issue);
        execute("UPDATE event_log SET payload=decode('00','hex') WHERE stream_id=?", itemId);
        fullPassOver();
        assertEquals(0, count(LEFT_OUT, itemId));
    }

    /** The refusal is what the operator came to read. */
    @Test
    void aRefusedLabelKeepsItsItem() throws Exception {
        audit("900456");
        fullPassOver(ticket());
        assertEquals("actor_not_allowed", store.load(itemId).policy().ignored().getFirst().reason());
        fullPassOver(ticket());
        assertEquals(0, count(LEFT_OUT, itemId));
    }

    /** Its last observation shows nothing. The refusal is in its history, and somebody may still come to read why. */
    @Test
    void anItemWhoseRefusedLabelWasRemovedStays() throws Exception {
        audit("900456");
        fullPassOver(ticket());
        fullPassOver(unlabelled());
        assertTrue(store.load(itemId).policy().ignored().isEmpty());
        fullPassOver();
        assertEquals(0, count(LEFT_OUT, itemId));
        assertEquals(1, listed("not_eligible").total());
    }

    @Test
    void aDeliveryAboutATicketWithNoFactoryLabelMakesNoItem() throws Exception {
        var delivery = signed("900123");
        unlabelled();
        assertEquals(itemId, intake.accept(delivery));
        assertNull(store.load(itemId));
        assertEquals(0, count("SELECT count(*) FROM work_item WHERE source_id=?", source));
        assertEquals("healthy", sources.get(source).orElseThrow().health());
    }
}
