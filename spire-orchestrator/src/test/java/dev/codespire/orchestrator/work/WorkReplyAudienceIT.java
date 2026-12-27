package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkGate;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.worksource.*;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The readers of a comment can change while its reply waits, so the tracker decides at the write (artyomsv/code-spire#621). */
@QuarkusTest
class WorkReplyAudienceIT extends WorkTicketCommandFixture {
    private static final long COMMENT = 70501;
    @Inject EncryptionService encryption;
    @Inject WorkClock clock;

    @Test
    void anOpenCommentIsAnsweredOnceAndNamedToTheTracker() throws Exception {
        WorkGate gate = refusedCommand();
        Tracker tracker = new Tracker(() -> "70999");
        WorkSourceEffects outbox = outbox(tracker);

        assertTrue(outbox.dispatch(reply()));
        assertFalse(outbox.dispatch(reply()));

        assertEquals("sent", effects.status(reply()).state());
        assertEquals("70999", effects.status(reply()).remoteId());
        assertEquals(1, tracker.asked.size());
        assertEquals(String.valueOf(COMMENT), tracker.asked.getFirst().commentId());
        assertTrue(tracker.asked.getFirst().text().contains(command(gate)), tracker.asked.getFirst().text());
    }

    /** Restricted or deleted after the reply was queued: the tracker gives no clear yes, and the reply ends. */
    @Test
    void aCommentThatIsNoLongerOpenEndsItsReply() throws Exception {
        WorkGate gate = refusedCommand();
        Tracker tracker = new Tracker(() -> null);
        WorkSourceEffects outbox = outbox(tracker);

        assertFalse(outbox.dispatch(reply()));
        assertFalse(outbox.dispatch(reply()));

        assertEquals(1, tracker.asked.size(), "an ended reply is not tried again");
        assertEquals("refused", effects.status(reply()).state());
        assertEquals("comment_not_open", effects.status(reply()).reason());
        assertEquals(1, receipts("command_refused:command_incomplete"));
        stillOpen(gate);
    }

    @Test
    void aFaultThatPassesDelaysTheReply() throws Exception {
        refusedCommand();
        Tracker down = new Tracker(() -> WorkSourceException.beforeWrite(() -> { throw new WorkSourceException("TEST-outage"); }));

        assertFalse(outbox(down).dispatch(reply()));

        assertEquals("pending", effects.status(reply()).state());
        Tracker back = new Tracker(() -> "70999");
        assertTrue(outbox(back).dispatch(reply()));
        assertEquals(1, back.asked.size());
        assertEquals("sent", effects.status(reply()).state());
    }

    /** Nobody can ask about it, so the tracker is not even opened. */
    @Test
    void aReplyThatDoesNotNameItsCommentIsNeverSent() throws Exception {
        refusedCommand();
        execute("UPDATE work_tracker_outbox SET reply_comment_id=NULL WHERE effect_id=?", reply());
        Tracker tracker = new Tracker(() -> "70999");

        assertFalse(outbox(tracker).dispatch(reply()));

        assertEquals(0, tracker.asked.size());
        assertEquals("refused", effects.status(reply()).state());
        assertEquals("comment_not_open", effects.status(reply()).reason());
    }

    private WorkGate refusedCommand() throws Exception {
        WorkGate gate = planGate();
        says(COMMENT, "/approve looks good", gate.openedAt().plusSeconds(1));
        assertEquals("pending", effects.status(reply()).state());
        return gate;
    }

    private UUID reply() { return replyTo(itemId, COMMENT); }

    /** The outbox on the real rows and registration, with this client as the tracker. */
    private WorkSourceEffects outbox(WorkSource tracker) {
        WorkSourceEffects outbox = new WorkSourceEffects();
        outbox.dataSource = dataSource;
        outbox.store = store;
        outbox.mapper = mapper;
        outbox.encryption = encryption;
        outbox.clock = clock;
        outbox.sources = new WorkSourceRegistry() {
            @Override public Optional<Source> get(UUID id) { return sources.get(id); }
            @Override public WorkSource client(Source source) { return tracker; }
        };
        return outbox;
    }

    /** Takes replies only: an ordinary comment would skip the question. */
    private static final class Tracker implements WorkSource {
        private final List<Reply> asked = new ArrayList<>();
        private final Supplier<String> outcome;

        private Tracker(Supplier<String> outcome) { this.outcome = outcome; }

        @Override public Set<Capability> capabilities() { return Set.of(Capability.COMMENT); }
        @Override public String reply(WorkIssueLocation issue, Reply reply) {
            asked.add(reply);
            return outcome.get();
        }
        @Override public WorkPage<WorkIssueLocation> candidates(String cursor) { throw new AssertionError("candidates"); }
        @Override public Fetch fetch(WorkIssueLocation issue) { throw new AssertionError("fetch"); }
        @Override public WorkPage<LabelEvent> labelEvents(WorkIssueLocation issue, String cursor) { throw new AssertionError("labels"); }
        @Override public String comment(WorkIssueLocation issue, String text, String key) { throw new AssertionError("comment"); }
        @Override public void transition(WorkIssueLocation issue, String status, String key) { throw new AssertionError("transition"); }
    }
}
