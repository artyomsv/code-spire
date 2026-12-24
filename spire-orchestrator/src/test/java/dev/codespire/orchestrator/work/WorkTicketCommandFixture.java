package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import io.quarkus.test.junit.QuarkusMock;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** Comments of an allowed person on the ticket, and what the factory records and answers. */
abstract class WorkTicketCommandFixture extends WorkGateFixture {
    static final String ALLOWED = "900123";
    @Inject WorkSourceEffects effects;

    void says(long id, String text, Instant at) throws Exception {
        intake.accept(comment(new TicketComment(id, text, ALLOWED, at), "TEST-delivery-" + id));
    }

    /** The factory's clock. WorkClock has one method, so this fake covers every path. */
    void clockAt(Instant now) {
        QuarkusMock.installMockForType(new WorkClock() { @Override public Instant now() { return now; } }, WorkClock.class);
    }

    /** A time that is after the decision on any clock, with the factory's clock there too: a comment is never later than now. */
    Instant wellAfter(WorkGate gate) {
        Instant later = gate.openedAt().plusSeconds(60);
        clockAt(later);
        return later;
    }

    long receipts(String outcome) throws Exception {
        return count("SELECT count(*) FROM work_activity_receipt WHERE work_item_id=? AND channel='tracker' AND outcome=?", itemId, outcome);
    }

    void stillOpen(WorkGate gate) {
        WorkItemEvent item = store.load(itemId);
        assertEquals(gate, item.gate());
        assertEquals("waiting_approval", item.workflowStatus());
    }

    static UUID replyTo(String item, long id) { return WorkTicketComments.replyId(item, "tracker", String.valueOf(id)); }

    /** Sends the reply to one comment and reads what the tracker got. */
    String posted(long id) throws Exception {
        forge.stubFor(get(urlEqualTo(path + "/comments?per_page=100&page=1")).willReturn(okJson("[]")));
        forge.stubFor(post(urlEqualTo(path + "/comments")).willReturn(okJson("{\"id\":70999}")));
        assertTrue(effects.dispatch(replyTo(itemId, id)));
        return onlyPost();
    }

    String onlyPost() throws Exception {
        var requests = forge.findAll(postRequestedFor(urlEqualTo(path + "/comments")));
        assertEquals(1, requests.size());
        return mapper.readTree(requests.getFirst().getBodyAsString()).path("body").asText();
    }
}
