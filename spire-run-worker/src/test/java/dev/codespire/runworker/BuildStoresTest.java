package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.store.BuildStoresCurrent;
import dev.codespire.contract.store.SealedBuildStore;
import io.quarkus.test.junit.QuarkusTest;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** What a worker keeps of the build stores it hears of. */
@QuarkusTest
class BuildStoresTest extends BuildStoreCase {

    private SealedBuildStore listed(UUID id, long revision) {
        return sealed(connection(id, revision), SealedBuildStore.aadForList(id));
    }

    @Test
    void aNewerRevisionReplacesTheKeysAndAnOlderOneDoesNot() {
        UUID id = newId();

        stores.apply(new BuildStoresCurrent(List.of(listed(id, 2)), List.of()));
        stores.apply(new BuildStoresCurrent(List.of(listed(id, 1)), List.of()));
        assertEquals("TEST-KEY-2", accessKeyOf(id));

        stores.apply(new BuildStoresCurrent(List.of(listed(id, 3)), List.of()));
        assertEquals("TEST-KEY-3", accessKeyOf(id));
    }

    /** A list from an orchestrator that does not know a store yet must not take the store of a waiting build away. */
    @Test
    void aListThatDoesNotNameAStoreLeavesIt() {
        UUID id = knownStore();

        stores.apply(new BuildStoresCurrent(List.of(listed(newId(), 1)), List.of()));

        assertTrue(stores.find(id).isPresent());
    }

    @Test
    void aStoreThatTheListCallsDeletedIsForgotten() {
        UUID deleted = knownStore();
        UUID other = knownStore();

        stores.apply(new BuildStoresCurrent(List.of(), List.of(deleted)));

        assertTrue(stores.find(deleted).isEmpty());
        assertTrue(stores.find(other).isPresent());
    }

    /** A command, or an older list, can arrive after the delete. The keys must not come back, with any revision. */
    @Test
    void aDeletedStoreNeverComesBack() throws Exception {
        UUID known = knownStore();
        UUID neverHeardOf = newId();
        stores.apply(new BuildStoresCurrent(List.of(), List.of(known, neverHeardOf)));

        for (UUID deleted : List.of(known, neverHeardOf)) {
            stores.learn(sealed(connection(deleted, 9), SealedBuildStore.aadForRun("TEST-run")),
                    SealedBuildStore.aadForRun("TEST-run"));

            assertTrue(stores.find(deleted).isEmpty());
            assertFalse(hasKeys(deleted));
        }
    }

    private boolean hasKeys(UUID id) throws Exception {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM runworker.build_store WHERE id=? AND connection IS NOT NULL")) {
            ps.setObject(1, id);
            try (ResultSet row = ps.executeQuery()) {
                return row.next();
            }
        }
    }

    /** One store that cannot be opened must not cost the others of the list. */
    @Test
    void aStoreThatCannotBeOpenedIsNotKeptAndHoldsUpNothing() {
        UUID broken = newId();
        UUID good = newId();
        SealedBuildStore ofAnother = sealed(connection(broken, 1), SealedBuildStore.aadForList(good));

        assertDoesNotThrow(() -> stores.apply(new BuildStoresCurrent(List.of(ofAnother, listed(good, 1)), List.of())));

        assertTrue(stores.find(broken).isEmpty());
        assertTrue(stores.find(good).isPresent());
    }

    /** The id and the revision outside are readable by anyone on the bus; only the encrypted ones count. */
    @Test
    void anOutsideThatDiffersFromTheInsideIsRefused() {
        UUID id = newId();
        SealedBuildStore real = listed(id, 1);

        stores.apply(new BuildStoresCurrent(List.of(new SealedBuildStore(id, 9, real.connection())), List.of()));

        assertTrue(stores.find(id).isEmpty());
    }

    @Test
    void theKeysAreEncryptedInTheTable() throws Exception {
        UUID id = knownStore();

        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT connection FROM runworker.build_store WHERE id=?")) {
            ps.setObject(1, id);
            try (ResultSet row = ps.executeQuery()) {
                assertTrue(row.next());
                String stored = new String(row.getBytes(1), StandardCharsets.ISO_8859_1);
                assertFalse(stored.contains(SECRET));
                assertFalse(stored.contains("TEST-KEY"));
            }
        }
    }
}
