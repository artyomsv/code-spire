package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.encryption.EncryptionService;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** A title is kept beside the work and never stops it (artyomsv/code-spire#643, ADR-043). */
@QuarkusTest
class WorkItemTitleFailureTest extends WorkItemTitleFixture {
    @Test
    void aTitleThatCannotBeEncryptedStopsNoAdmissionAndTheNextScanStoresIt() throws Exception {
        QuarkusMock.installMockForType(titlesWith(new Failing()), WorkItemTitles.class);

        scan(ticket());

        assertEquals(1, store.history(itemId).size());
        assertEquals(1, count("SELECT count(*) FROM work_item WHERE id=?", itemId));
        assertNull(ciphertext());

        QuarkusMock.installMockForType(titlesWith(encryption), WorkItemTitles.class);
        scan(ticket());

        assertEquals(TITLE, title());
        assertEquals(1, store.history(itemId).size());
    }

    /** The item exists and is left out of the lists, so the page itself carries the title and no ticket is read. */
    @Test
    void aTitleThatCannotBeEncryptedDoesNotHoldThePageBack() throws Exception {
        ObjectNode idle = discoverLeftOut();
        byte[] first = ciphertext();
        QuarkusMock.installMockForType(titlesWith(new Failing()), WorkItemTitles.class);

        scan(idle.deepCopy().put("title", RENAMED));

        assertArrayEquals(first, ciphertext());
        assertEquals(0, count("SELECT count(*) FROM work_source WHERE id=? AND scan_batch IS NOT NULL", source));
        assertEquals(1, count("SELECT count(*) FROM work_source WHERE id=? AND health='healthy'", source));
    }

    /**
     * In PostgreSQL a failed statement ends the whole transaction, unless it is undone to a savepoint. On a pooled
     * connection in a JTA transaction, as in the application: there the pool refuses Connection.rollback(Savepoint).
     */
    @Test
    void aFailedStatementLeavesTheTransactionOfTheCallerUsable() throws Exception {
        discoverIdle();
        assertNotNull(ciphertext());

        QuarkusTransaction.requiringNew().run(() -> {
            try (Connection c = dataSource.getConnection(); Statement statement = c.createStatement();
                 PreparedStatement own = c.prepareStatement("UPDATE work_item SET title=NULL,title_changed_at=NULL WHERE id=?")) {
                own.setString(1, itemId);
                own.executeUpdate(); // the caller's own work
                statement.execute("SET LOCAL search_path TO pg_catalog"); // no work_item table here

                titles.refresh(c, Map.of(itemId, seen(RENAMED, 1)));

                statement.execute("SELECT 1");
            } catch (SQLException failure) {
                throw new IllegalStateException(failure);
            }
        });

        assertNull(ciphertext(), "the caller's work is committed, the title is not");
    }

    /** The first page of a new source names up to 100 tickets that have no row yet. */
    @Test
    void onlyATicketThatHasARowIsEncrypted() throws Exception {
        discoverIdle();
        execute("UPDATE work_item SET title=NULL,title_changed_at=NULL WHERE id=?", itemId);
        Counting counting = new Counting(encryption);

        try (Connection c = dataSource.getConnection()) {
            titlesWith(counting).refresh(c, Map.of("TEST-undiscovered", seen(TITLE, 0), itemId, seen(TITLE, 0)));
        }

        assertEquals(1, counting.encrypted);
        assertEquals(TITLE, title());
    }

    private static WorkItemTitles titlesWith(EncryptionService encryption) {
        WorkItemTitles titles = new WorkItemTitles();
        titles.encryption = encryption;
        return titles;
    }

    private static final class Failing extends EncryptionService {
        private Failing() {
            super(generateKeysetBase64());
        }

        @Override
        public byte[] encrypt(byte[] plaintext, String aad) {
            throw new IllegalStateException("TEST-encryption failed");
        }
    }

    private static final class Counting extends EncryptionService {
        private final EncryptionService real;
        private int encrypted;

        private Counting(EncryptionService real) {
            super(generateKeysetBase64());
            this.real = real;
        }

        @Override
        public byte[] encrypt(byte[] plaintext, String aad) {
            encrypted++;
            return real.encrypt(plaintext, aad);
        }

        @Override
        public byte[] decrypt(byte[] ciphertext, String aad) {
            return real.decrypt(ciphertext, aad);
        }
    }
}
