package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.worksource.TicketTitle;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import static org.junit.jupiter.api.Assertions.*;

/** Reads of one ticket that finish out of order: the tracker's own time of the change decides (artyomsv/code-spire#643). */
@QuarkusTest
class WorkItemTitleOrderTest extends WorkItemTitleFixture {
    /** The page was read before the rename and is stored after the delivery that saw it. */
    @Test
    void aDelayedPageCannotReplaceANewerTitle() throws Exception {
        ObjectNode idle = discoverIdle();
        observe(seen(RENAMED, 10));

        scan(idle.deepCopy().put("title", "TEST-delayed title").put("updated_at", CHANGED.plusSeconds(300).toString()));

        assertEquals(RENAMED, title());
    }

    /** Renamed there and back: the title is the stored one again, and the read in between is still late. */
    @Test
    void anUnchangedTitleKeepsItsBytesAndTakesTheNewTime() throws Exception {
        discoverIdle();
        byte[] first = ciphertext();
        try (NoticeTap tap = NoticeTap.listen()) {
            tap.drain(QUIET);
            observe(seen(TITLE, 20));
            assertFalse(tap.drain(QUIET).contains(itemId), "no screen shows the time");
        }
        assertArrayEquals(first, ciphertext());

        observe(seen(RENAMED, 10));

        assertEquals(TITLE, title());
    }

    @Test
    void aReadWithNoTimeCannotReplaceATitleThatHasOne() throws Exception {
        discoverIdle();

        observe(new TicketTitle(RENAMED, null).startedAt(Instant.now()));

        assertEquals(TITLE, title());
    }

    /** The first comparison takes no lock, so only the second one, on the locked row, can see this writer. */
    @Test
    void aTitleStoredBetweenTheComparisonAndTheWriteIsKept() throws Exception {
        discoverIdle();
        WorkItemTitles subject = new WorkItemTitles();
        subject.encryption = new Interrupted(encryption, () -> observe(seen("TEST-newest title", 20)));

        try (Connection c = dataSource.getConnection()) {
            subject.refresh(c, Map.of(itemId, seen(RENAMED, 10)));
        }

        assertEquals("TEST-newest title", title());
    }

    private void observe(TicketTitle title) throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            titles.refresh(c, Map.of(itemId, title));
        }
    }

    /** Lets another writer commit once, right after the first stored title was read. */
    private static final class Interrupted extends EncryptionService {
        private final EncryptionService real;
        private Executable competing;

        private Interrupted(EncryptionService real, Executable competing) {
            super(generateKeysetBase64());
            this.real = real;
            this.competing = competing;
        }

        @Override
        public byte[] encrypt(byte[] plaintext, String aad) {
            return real.encrypt(plaintext, aad);
        }

        @Override
        public byte[] decrypt(byte[] ciphertext, String aad) {
            byte[] plaintext = real.decrypt(ciphertext, aad);
            Executable once = competing;
            competing = null;
            if (once != null) assertDoesNotThrow(once);
            return plaintext;
        }
    }
}
