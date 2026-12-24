package dev.codespire.orchestrator.work;

import dev.codespire.encryption.EncryptionService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import org.jboss.logging.Logger;

/**
 * The ticket title kept on its work item (artyomsv/code-spire#643, ADR-043), encrypted under an AAD that names the row and
 * the column. It is a copy for the screens: no decision reads it, and no event, outbox row or log line may hold it.
 */
@ApplicationScoped
class WorkItemTitles {
    private static final Logger LOG = Logger.getLogger(WorkItemTitles.class);

    @Inject
    EncryptionService encryption;

    /** @param title null when the stored bytes cannot be decrypted */
    private record Stored(byte[] ciphertext, String title) {
    }

    static String aad(String id) {
        return "work-item:" + id + ":title";
    }

    /** The titles by item id. An item with no title, or with one that cannot be decrypted, is left out. */
    Map<String, String> read(Connection c, Collection<String> ids) throws SQLException {
        Map<String, String> titles = new HashMap<>();
        stored(c, ids).forEach((id, stored) -> {
            if (stored.title() != null) titles.put(id, stored.title());
        });
        return titles;
    }

    /** Keeps one observed title; see {@link #refresh(Connection, Map)}. */
    void refresh(Connection c, String id, String title) throws SQLException {
        if (title != null) refresh(c, Map.of(id, title));
    }

    /**
     * Keeps the observed titles, by item id, of the items that exist. A blank title says nothing, and an unchanged one
     * writes nothing, so it sends no change notice. A row that another transaction holds is left for the next observation:
     * the scan calls this under the source's lock, and that transaction may wait for the same lock.
     */
    void refresh(Connection c, Map<String, String> observed) throws SQLException {
        if (observed.isEmpty()) return;
        Map<String, Stored> stored = stored(c, observed.keySet());
        for (Map.Entry<String, String> entry : observed.entrySet()) {
            String title = entry.getValue();
            Stored before = stored.get(entry.getKey());
            if (title.isBlank() || before != null && title.equals(before.title())) continue;
            write(c, entry.getKey(), title, before == null ? null : before.ciphertext());
        }
    }

    /** Only over the bytes that were compared, so two observations of one new title write it once. */
    private void write(Connection c, String id, String title, byte[] before) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                UPDATE work_item SET title = ? WHERE id = (
                    SELECT id FROM work_item WHERE id = ? AND title IS NOT DISTINCT FROM ?
                    FOR NO KEY UPDATE SKIP LOCKED)
                """)) {
            ps.setBytes(1, encryption.encrypt(title.getBytes(StandardCharsets.UTF_8), aad(id)));
            ps.setString(2, id);
            ps.setBytes(3, before);
            ps.executeUpdate();
        }
    }

    private Map<String, Stored> stored(Connection c, Collection<String> ids) throws SQLException {
        Map<String, Stored> stored = new HashMap<>();
        String unreadable = null;
        Array wanted = c.createArrayOf("text", ids.toArray());
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, title FROM work_item WHERE title IS NOT NULL AND id = ANY(?)")) {
            ps.setArray(1, wanted);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String id = rs.getString(1);
                    byte[] ciphertext = rs.getBytes(2);
                    String title = open(id, ciphertext);
                    if (title == null) unreadable = id;
                    stored.put(id, new Stored(ciphertext, title));
                }
            }
        }
        // One line for a whole page, with the id alone.
        if (unreadable != null) LOG.warnf("A stored ticket title cannot be decrypted, for example of work item %s", unreadable);
        return stored;
    }

    private String open(String id, byte[] ciphertext) {
        try {
            return new String(encryption.decrypt(ciphertext, aad(id)), StandardCharsets.UTF_8);
        } catch (IllegalStateException unreadable) {
            return null;
        }
    }
}
