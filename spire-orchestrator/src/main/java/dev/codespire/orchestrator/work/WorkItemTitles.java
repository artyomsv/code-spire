package dev.codespire.orchestrator.work;

import dev.codespire.encryption.EncryptionService;
import dev.codespire.worksource.TicketTitle;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jboss.logging.Logger;

/**
 * The ticket title kept on its work item (artyomsv/code-spire#643, ADR-043), encrypted under an AAD that names the row and
 * the column. It is a copy for the screens: no decision reads it, and no event, outbox row or log line may hold it.
 */
@ApplicationScoped
class WorkItemTitles {
    private static final Logger LOG = Logger.getLogger(WorkItemTitles.class);
    /**
     * Who reads the item's tracker now: the source's account, its bot and its token. The token is named by a digest of its
     * ciphertext, which is new each time a token is saved, also for the same bot, and stays through any other edit.
     */
    private static final String ACCOUNT = "concat_ws(':', a.id, a.bot_account_id, encode(sha256(convert_to(a.auth_secret, 'UTF8')), 'hex'))";
    /**
     * A title counts as none when the live tracker read would be refused: the source, its repository or its account is
     * switched off ({@link WorkSourceRegistry#client}), the tracker refused the present account ({@link WorkTitleAccess}),
     * or another account or token saw it, because the present one may not be allowed to read that ticket.
     */
    static final String SHOWN = "s.enabled AND r.enabled AND a.enabled AND NOT s.titles_refused AND NOT w.title_refused"
            + " AND w.title_account = " + ACCOUNT;
    /** The tables that {@link #SHOWN} names. */
    static final String FROM = " FROM work_item w JOIN work_source s ON s.id = w.source_id JOIN repository r ON r.id = s.repository_id"
            + " JOIN scm_provider a ON a.id = s.account_id";
    private static final String READ = "SELECT w.id, CASE WHEN " + SHOWN + " THEN w.title END,"
            + " CASE WHEN " + SHOWN + " THEN w.title_changed_at END" + FROM + " WHERE w.id = ANY(?)";
    private static final String HOLD = READ + " FOR NO KEY UPDATE OF w SKIP LOCKED";
    /** Every caller holds the source and its account, unchanged since the ticket was read, so the present account saw it. */
    private static final String WRITE = "UPDATE work_item SET title = ?, title_changed_at = ?, title_refused = false, title_account = (SELECT " + ACCOUNT
            + " FROM work_source s JOIN scm_provider a ON a.id = s.account_id WHERE s.id = work_item.source_id) WHERE id = ?";
    private static final String CHECKED = "UPDATE work_item SET title_checked_at = now() WHERE id IN"
            + " (SELECT id FROM work_item WHERE id = ANY(?) FOR NO KEY UPDATE SKIP LOCKED)";
    private static final String SAVEPOINT = "SAVEPOINT work_item_titles";
    private static final String RELEASE = "RELEASE " + SAVEPOINT;
    private static final String UNDO = "ROLLBACK TO " + SAVEPOINT;

    @Inject
    EncryptionService encryption;

    /** What a row has. No ciphertext: no title, or one that is not {@link #SHOWN}. No text beside one: it cannot be decrypted. */
    private record Stored(byte[] ciphertext, String text, Instant changedAt) {
        /** A blank title says nothing, and a read of the ticket as it was before the stored one is late. */
        boolean yieldsTo(TicketTitle observed) {
            if (observed.text().isBlank() || isNewerThan(observed.changedAt())) return false;
            return !observed.text().equals(text) || !Objects.equals(observed.changedAt(), changedAt);
        }

        private boolean isNewerThan(Instant observed) {
            return changedAt != null && (observed == null || observed.isBefore(changedAt));
        }
    }

    private record Update(String id, byte[] ciphertext, Instant changedAt) {
    }

    private record Unreadable(String id, IllegalStateException cause) {
    }

    static String aad(String id) {
        return "work-item:" + id + ":title";
    }

    /** The titles by item id. One that cannot be decrypted, or that is not {@link #SHOWN}, is left out. */
    Map<String, String> read(Connection c, Collection<String> ids) throws SQLException {
        Map<String, String> titles = new HashMap<>();
        for (Map.Entry<String, Stored> entry : stored(c, ids, READ).entrySet()) {
            if (entry.getValue().text() != null) titles.put(entry.getKey(), entry.getValue().text());
        }
        return titles;
    }

    /** Keeps one observed title; see {@link #refresh(Connection, Map)}. */
    void refresh(Connection c, String id, TicketTitle title) throws SQLException {
        if (title != null) refresh(c, Map.of(id, title));
    }

    /**
     * Keeps the observed titles, by item id, of the items that exist. It never fails the work it is called beside: a
     * failure undoes the titles alone, and the next observation tries again.
     *
     * @throws SQLException only when the caller's transaction cannot go on either
     */
    void refresh(Connection c, Map<String, TicketTitle> observed) throws SQLException {
        if (observed.isEmpty()) return;
        // A failed statement aborts a Postgres transaction, unless it is rolled back to a savepoint. As SQL, because the
        // pool refuses Connection.rollback(Savepoint) on a connection that is part of a JTA transaction.
        boolean inTransaction = !c.getAutoCommit();
        if (inTransaction) execute(c, SAVEPOINT);
        try {
            replace(c, observed);
            checked(c, observed.keySet());
            if (inTransaction) execute(c, RELEASE);
        } catch (SQLException | RuntimeException failure) {
            LOG.warnf(failure, "Ticket titles were not stored, for example of work item %s", observed.keySet().iterator().next());
            if (inTransaction) execute(c, UNDO);
        }
    }

    /** Puts the tickets at the end of the line of {@link WorkTitleRecheck}. As in {@link #replace}, a held row is left out. */
    void checked(Connection c, Collection<String> ids) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(CHECKED)) {
            ps.setArray(1, c.createArrayOf("text", ids.toArray()));
            ps.executeUpdate();
        }
    }

    private static void execute(Connection c, String sql) throws SQLException {
        try (Statement statement = c.createStatement()) {
            statement.execute(sql);
        }
    }

    /**
     * Compares first without a lock, so an unchanged page writes no title, then again on the locked rows, so a
     * title that another transaction stored in between is not lost. A row that another transaction holds is left for the
     * next observation: the scan calls this under the source's lock, and that transaction may wait for the same lock.
     */
    private void replace(Connection c, Map<String, TicketTitle> observed) throws SQLException {
        Set<String> behind = new HashSet<>();
        for (Map.Entry<String, Stored> entry : stored(c, observed.keySet(), READ).entrySet()) {
            if (entry.getValue().yieldsTo(observed.get(entry.getKey()))) behind.add(entry.getKey());
        }
        if (behind.isEmpty()) return;
        for (Map.Entry<String, Stored> entry : stored(c, behind, HOLD).entrySet()) {
            String id = entry.getKey();
            if (entry.getValue().yieldsTo(observed.get(id))) write(c, update(id, entry.getValue(), observed.get(id)));
        }
    }

    /** An unchanged title keeps its bytes, so a ticket that changed elsewhere sends no change notice (V172). */
    private Update update(String id, Stored now, TicketTitle title) {
        byte[] ciphertext = title.text().equals(now.text()) ? now.ciphertext()
                : encryption.encrypt(title.text().getBytes(StandardCharsets.UTF_8), aad(id));
        return new Update(id, ciphertext, title.changedAt());
    }

    private static void write(Connection c, Update update) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(WRITE)) {
            ps.setBytes(1, update.ciphertext());
            ps.setTimestamp(2, update.changedAt() == null ? null : Timestamp.from(update.changedAt()));
            ps.setString(3, update.id());
            ps.executeUpdate();
        }
    }

    /** The rows that exist, also those with no title yet. */
    private Map<String, Stored> stored(Connection c, Collection<String> ids, String select) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(select)) {
            ps.setArray(1, c.createArrayOf("text", ids.toArray()));
            try (ResultSet rs = ps.executeQuery()) {
                return opened(rs);
            }
        }
    }

    private Map<String, Stored> opened(ResultSet rs) throws SQLException {
        Map<String, Stored> stored = new HashMap<>();
        List<Unreadable> unreadable = new ArrayList<>();
        while (rs.next()) {
            String id = rs.getString(1);
            byte[] ciphertext = rs.getBytes(2);
            Timestamp changedAt = rs.getTimestamp(3);
            stored.put(id, new Stored(ciphertext, open(id, ciphertext, unreadable), changedAt == null ? null : changedAt.toInstant()));
        }
        // One line for a whole page, with the first failure and its id.
        if (!unreadable.isEmpty()) LOG.warnf(unreadable.getFirst().cause(),
                "A stored ticket title cannot be decrypted, for example of work item %s", unreadable.getFirst().id());
        return stored;
    }

    private String open(String id, byte[] ciphertext, List<Unreadable> unreadable) {
        if (ciphertext == null) return null;
        try {
            return new String(encryption.decrypt(ciphertext, aad(id)), StandardCharsets.UTF_8);
        } catch (IllegalStateException failure) {
            unreadable.add(new Unreadable(id, failure));
            return null;
        }
    }
}
