package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand.PostComments;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

@QuarkusTest
class HeldPostsIT extends PostStoreFixture {
    @Test
    void terminalFailureRetainsEncryptedPostWithoutCredentialsOrDiff() {
        String id = fixtureId;
        PostComments sent = start(id);
        PostRun run = PostRun.of(sent);
        assertTrue(store.hold(sent));
        assertTrue(store.fail(run, "Posting failed"));
        assertFalse(store.pending(run));
        assertTrue(store.reached(id, COMMIT));
        assertFalse(store.schedule(run, 2, new PostPendingStore.Pause(java.time.Instant.now(), "backoff")));
        assertEquals(Optional.of(sent.withScmCredential(null)), store.heldFor(run));
        String column = stored(id).orElseThrow();
        assertTrue(held.readable(new PostRun(id, COMMIT, run.token()), column));
        assertFalse(held.readable(new PostRun(id, COMMIT, "TEST-another-run"), column));
        assertFalse(held.readable(new PostRun(id, COMMIT, run.token()), "TEST-invalid"));
        assertFalse(column.contains("TEST-plain-finding"));
        String json = encryption.decryptString(column, id);
        assertFalse(json.contains("TEST-credential"));
        assertFalse(json.contains("\"diff\""));
        assertTrue(json.contains("TEST-plain-finding"));
    }

    @Test
    void replacementRetiresOnlyItsPredecessorAndRejectsLateWrites() {
        String id = fixtureId;
        PostComments old = start(id);
        PostRun previous = PostRun.of(old);
        assertTrue(store.hold(old));
        PostComments replacement = start(id);
        PostRun current = PostRun.of(replacement);
        assertTrue(stored(id).isEmpty());
        assertTrue(store.hold(replacement));
        assertFalse(store.hold(old));
        assertFalse(store.hold(post(id, current.token(), "replay")));
        assertFalse(store.fail(previous, "late"));
        assertFalse(store.schedule(previous, 2, new PostPendingStore.Pause(java.time.Instant.now(), "backoff")));
        store.done(previous);
        assertTrue(store.heldFor(previous).isEmpty());
        assertEquals(Optional.of(replacement.withScmCredential(null)), store.heldFor(current));
        store.done(current);
        assertTrue(stored(id).isEmpty());
        assertFalse(store.hold(replacement));
    }

    @Test
    void missingAndDamagedRowsStillBelongToPosting() throws Exception {
        String id = fixtureId;
        PostComments sent = start(id);
        PostRun run = PostRun.of(sent);
        assertTrue(store.hold(sent));
        replacePayload(id, "invalid");
        assertThrows(PostPendingStore.Unreadable.class, () -> store.heldFor(run));
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("DELETE FROM review_post_pending WHERE review_id = ?")) {
            ps.setString(1, id);
            ps.executeUpdate();
        }
        assertTrue(store.pending(run));
        assertTrue(store.heldFor(run).isEmpty());
        assertFalse(store.hold(sent));
    }

    @Test
    void ciphertextOfAnotherRunWithTheSameAssociatedDataIsRejected() throws Exception {
        String id = fixtureId;
        assertTrue(store.hold(start(id)));
        String stale = stored(id).orElseThrow();
        PostComments next = start(id);
        assertTrue(store.hold(next));
        replacePayload(id, stale);
        assertThrows(PostPendingStore.Unreadable.class, () -> store.heldFor(PostRun.of(next)));
        assertTrue(store.heldFor(new PostRun(id, "other-head", next.runToken())).isEmpty());
    }

    @Test
    void noRunTokenCannotDispatch() {
        String id = fixtureId;
        assertThrows(IllegalStateException.class, () -> store.hold(start(id).withRunToken(null)));
        assertTrue(stored(id).isEmpty());
    }

}
