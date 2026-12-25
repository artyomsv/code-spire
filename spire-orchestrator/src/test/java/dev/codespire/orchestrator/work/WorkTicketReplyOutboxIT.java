package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.worksource.*;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;

/** A reply waits in the outbox: the tracker may be down, and the decision may end before it is sent. */
@QuarkusTest
class WorkTicketReplyOutboxIT extends WorkTicketCommandFixture {
    @Inject EncryptionService encryption;
    @Inject WorkTicketComments comments;

    /** Building a client reads the repository's data at the tracker; neither the receipt nor the reply may need it. */
    @Test
    void aTrackerOutageDelaysTheReplyAndLosesNothing() throws Exception {
        WorkGate gate = planGate();
        forge.stubFor(get(urlEqualTo("/repos/" + scope)).willReturn(aResponse().withStatus(503)));

        says(70301, "/approve looks good", gate.openedAt().plusSeconds(1));

        assertEquals(1, receipts("command_refused:command_incomplete"));
        assertEquals(1, replies());
        assertThrows(WorkSourceException.class, () -> effects.dispatch(replyTo(itemId, 70301)));
        assertEquals("pending", effects.status(replyTo(itemId, 70301)).state(), "nothing was written, so it is tried again");

        forge.stubFor(get(urlEqualTo("/repos/" + scope)).willReturn(okJson(mapper.createObjectNode().put("id", 10001)
                .put("full_name", scope).put("html_url", forge.baseUrl() + "/" + scope).toString())));
        assertTrue(posted(70301).contains(command(gate)));
    }

    @Test
    void aReplySentAfterTheDecisionEndedOffersNoCommand() throws Exception {
        WorkGate gate = planGate();
        says(70302, "/approve looks good", gate.openedAt().plusSeconds(1));

        ends(gate);

        String body = posted(70302);
        assertTrue(body.contains("The command is not complete"), body);
        assertFalse(body.contains(gate.id().toString()), body);
    }

    /** The row stays OPEN until the expiry sweep; every answer is refused already. */
    @Test
    void aReplySentAfterTheDeadlineOffersNoCommand() throws Exception {
        WorkGate gate = planGate();
        says(70303, "/approve looks good", gate.openedAt().plusSeconds(1));

        clockAt(gate.expiresAt());

        assertFalse(posted(70303).contains(gate.id().toString()));
        assertEquals("OPEN", store.load(itemId).gate().state());
    }

    /**
     * The client is built, then the reads before the POST fail. No POST ran, so the reply is tried again, and its commands
     * are decided again: the decision that stood at the first claim has ended by the second.
     */
    @Test
    void aFailedReadBeforeThePostKeepsTheReplyAndDecidesItsCommandsAgain() throws Exception {
        WorkGate gate = planGate();
        says(70306, "/approve looks good", gate.openedAt().plusSeconds(1));
        forge.stubFor(get(urlEqualTo(path + "/comments?per_page=100&page=1")).willReturn(aResponse().withStatus(503)));

        assertFalse(effects.dispatch(replyTo(itemId, 70306)));

        assertEquals("pending", effects.status(replyTo(itemId, 70306)).state());
        assertNull(effects.status(replyTo(itemId, 70306)).reason());
        ends(gate);
        String body = posted(70306);
        assertTrue(body.contains("The command is not complete"), body);
        assertFalse(body.contains(gate.id().toString()), body);
    }

    /** A takeover refuses pending drafts only. One that was claimed at that moment must not come back as pending. */
    @Test
    void aDraftReleasedAfterATakeoverIsRefused() throws Exception {
        planGate();
        UUID attempt = UUID.randomUUID();
        QuarkusTransaction.requiringNew().run(() -> {
            try (Connection c = dataSource.getConnection()) {
                comments.draft(c, new WorkTicketComments.Draft(itemId, attempt,
                        new WorkSourceEffects.Intent(WorkSourceEffects.Kind.COMMENT, "TEST-draft")));
            } catch (SQLException failure) { throw new IllegalStateException(failure); }
        });
        UUID draft = WorkSourceEffects.draftId(attempt);
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch takenOver = new CountDownLatch(1);
        WorkSourceEffects outbox = outbox(new SilentTracker() {
            @Override public Set<Capability> capabilities() { return Set.of(Capability.COMMENT); }
            @Override public String comment(WorkIssueLocation issue, String text, String key) {
                return WorkSourceException.beforeWrite(() -> {
                    reading.countDown();
                    await().until(() -> takenOver.getCount() == 0);
                    throw new WorkSourceException("TEST-outage");
                });
            }
        });
        FutureTask<Boolean> sending = new FutureTask<>(() -> outbox.dispatch(draft));
        Thread.ofVirtual().start(sending);
        assertTrue(reading.await(10, TimeUnit.SECONDS));

        control.suspend(itemId, "scm", "TEST-takeover-" + attempt, "900123", null);
        assertEquals("uncertain", effects.status(draft).state(), "the takeover came while the row was claimed, and passed over it");
        takenOver.countDown();

        assertFalse(sending.get(15, TimeUnit.SECONDS));
        assertEquals("refused", effects.status(draft).state());
        assertEquals("work_item_invalidated", effects.status(draft).reason());
    }

    /** Recovery searches the ticket for the words that were sent, not for the words that were queued. */
    @Test
    void anUncertainReplyIsFoundByTheWordsThatWereSent() throws Exception {
        WorkGate gate = planGate();
        says(70304, "/approve looks good", gate.openedAt().plusSeconds(1));
        ends(gate);
        forge.stubFor(get(urlEqualTo(path + "/comments?per_page=100&page=1")).willReturn(okJson("[]")));
        forge.stubFor(post(urlEqualTo(path + "/comments")).willReturn(aResponse().withStatus(500)));
        assertFalse(effects.dispatch(replyTo(itemId, 70304)));
        assertEquals("uncertain", effects.status(replyTo(itemId, 70304)).state());

        forge.stubFor(get(urlEqualTo(path + "/comments?per_page=100&page=1")).willReturn(okJson(mapper.createArrayNode()
                .add(mapper.createObjectNode().put("id", 70999).put("body", onlyPost())).toString())));

        assertTrue(effects.dispatch(replyTo(itemId, 70304)));
        assertEquals("70999", effects.status(replyTo(itemId, 70304)).remoteId());
        onlyPost();
    }

    @Test
    void aTrackerThatTakesNoCommentsGetsNone() throws Exception {
        WorkGate gate = planGate();
        says(70305, "/approve looks good", gate.openedAt().plusSeconds(1));

        assertFalse(outbox(new SilentTracker()).dispatch(replyTo(itemId, 70305)));

        assertEquals("refused", effects.status(replyTo(itemId, 70305)).state());
        assertEquals("comment_unsupported", effects.status(replyTo(itemId, 70305)).reason());
    }

    private void ends(WorkGate gate) {
        WorkItemEvent item = store.load(itemId);
        append(item.decision(item.policyRevision(), item.authority(), item.policy(), item.phase(), "awaiting_input",
                "TEST-ended", "GATE_SUPERSEDED", gate.resolve("SUPERSEDED", null, "TEST-ended", null), item.progress()));
    }

    /** The outbox on the real rows and registration, with this client as the tracker. */
    private WorkSourceEffects outbox(WorkSource tracker) {
        WorkSourceEffects outbox = new WorkSourceEffects();
        outbox.dataSource = dataSource;
        outbox.store = store;
        outbox.mapper = mapper;
        outbox.encryption = encryption;
        outbox.sources = new WorkSourceRegistry() {
            @Override public Optional<Source> get(UUID id) { return sources.get(id); }
            @Override public WorkSource client(Source source) { return tracker; }
        };
        return outbox;
    }

    /** A client that can do nothing. */
    private static class SilentTracker implements WorkSource {
        @Override public Set<Capability> capabilities() { return Set.of(); }
        @Override public WorkPage<WorkIssueLocation> candidates(String cursor) { throw new AssertionError("candidates"); }
        @Override public Fetch fetch(WorkIssueLocation issue) { throw new AssertionError("fetch"); }
        @Override public WorkPage<LabelEvent> labelEvents(WorkIssueLocation issue, String cursor) { throw new AssertionError("labels"); }
        @Override public String comment(WorkIssueLocation issue, String text, String key) { throw new AssertionError("comment"); }
        @Override public void transition(WorkIssueLocation issue, String status, String key) { throw new AssertionError("transition"); }
    }
}
