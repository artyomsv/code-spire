package dev.codespire.orchestrator.work;

import dev.codespire.encryption.EncryptionService;
import dev.codespire.worksource.TicketTitle;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.sql.Array;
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
import java.util.function.UnaryOperator;
import org.jboss.logging.Logger;

/**
 * The ticket title kept on its work item (artyomsv/code-spire#643, ADR-043), and the names of the ticket's labels
 * (artyomsv/code-spire#644), each encrypted under an AAD that names the row and the column. They are a copy for the screens
 * and their search: no decision reads them, and no event, outbox row or log line may hold them.
 *
 * <p>What hides the title hides the labels, and {@link TitleReadOrder} says when, and which read replaces what is stored.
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
    private static final String SHOWN = "s.enabled AND r.enabled AND a.enabled AND " + TitleReadOrder.SHOWN + " AND w.title_account = " + ACCOUNT;
    private static final String FROM = " FROM work_item w JOIN work_source s ON s.id = w.source_id JOIN repository r ON r.id = s.repository_id"
            + " JOIN scm_provider a ON a.id = s.account_id";
    private static final String TITLES = "SELECT w.id, CASE WHEN " + SHOWN + " THEN w.title END" + FROM + " WHERE w.id = ANY(?)";
    private static final String LABELS = "SELECT w.id, CASE WHEN " + SHOWN + " THEN w.labels END" + FROM + " WHERE w.id = ANY(?)";
    /** Also what is hidden now, so a title that comes back keeps its bytes. What another account saw counts as none. */
    private static final String READ = "SELECT w.id, " + ofAccount("title") + ", " + ofAccount("title_changed_at") + ", " + ofAccount("title_read_at")
            + ", " + ofAccount("labels") + ", " + ofAccount("labels_changed_at") + ", " + ofAccount("labels_read_at") + FROM + " WHERE w.id = ANY(?)";
    private static final String HOLD = READ + " FOR NO KEY UPDATE OF w SKIP LOCKED";
    /** Every caller holds the source and its account, unchanged since the ticket was read, so the present account saw it. */
    private static final String WRITE = "UPDATE work_item SET title = ?, title_changed_at = ?, title_read_at = ?, labels = ?, labels_changed_at = ?,"
            + " labels_read_at = ?, title_account = (SELECT " + ACCOUNT
            + " FROM work_source s JOIN scm_provider a ON a.id = s.account_id WHERE s.id = work_item.source_id) WHERE id = ?";
    private static final String CHECKED = "UPDATE work_item SET title_checked_at = now() WHERE id IN"
            + " (SELECT id FROM work_item WHERE id = ANY(?) FOR NO KEY UPDATE SKIP LOCKED)";
    /**
     * The read saw each ticket, and an unchanged value is as new as the read. {@link WorkTitleAccess} notes the first as well,
     * but not for an item that this transaction makes. A value moves its time only while it is still the one that was compared.
     * GREATEST leaves NULL out. The times travel as text, because the driver writes the elements of an array without a zone.
     */
    private static final String SEEN = "UPDATE work_item w SET title_checked_at = now(), title_seen_at = GREATEST(w.title_seen_at, seen.started::timestamptz),"
            + " title_read_at = CASE WHEN w.title_read_at = seen.title::timestamptz THEN seen.started::timestamptz ELSE w.title_read_at END,"
            + " labels_read_at = CASE WHEN w.labels_read_at = seen.labels::timestamptz THEN seen.started::timestamptz ELSE w.labels_read_at END"
            + " FROM unnest(?::text[], ?::text[], ?::text[], ?::text[]) AS seen(id, started, title, labels) WHERE w.id = seen.id AND w.id IN"
            + " (SELECT id FROM work_item WHERE id = ANY(?) FOR NO KEY UPDATE SKIP LOCKED)";
    private static final String SAVEPOINT = "SAVEPOINT work_item_titles";
    private static final String RELEASE = "RELEASE " + SAVEPOINT;
    private static final String UNDO = "ROLLBACK TO " + SAVEPOINT;

    @Inject
    EncryptionService encryption;

    /** An encrypted value of a row, and the AAD that it was encrypted under. */
    private record Sealed(String id, byte[] ciphertext, String aad) {
    }

    private record Unreadable(String id, IllegalStateException cause) {
    }

    /** What a decrypted value says; it fails with an {@link IllegalStateException} that does not quote it. */
    private interface Reading<T> {
        T of(byte[] plaintext);
    }

    private static final Reading<String> TEXT = plaintext -> new String(plaintext, StandardCharsets.UTF_8);

    private static String ofAccount(String column) {
        return "CASE WHEN w.title_account = " + ACCOUNT + " THEN w." + column + " END";
    }

    static String aad(String id) {
        return "work-item:" + id + ":title";
    }

    static String labelsAad(String id) {
        return "work-item:" + id + ":labels";
    }

    /** The titles by item id. One that cannot be decrypted, or that is not {@link #SHOWN}, is left out. */
    Map<String, String> read(Connection c, Collection<String> ids) throws SQLException {
        return values(select(c, ids, TITLES), WorkItemTitles::aad, TEXT);
    }

    /** The names of the tickets' labels by item id, with the same items left out as in {@link #read}. */
    Map<String, Set<String>> labels(Connection c, Collection<String> ids) throws SQLException {
        return values(select(c, ids, LABELS), WorkItemTitles::labelsAad, LabelNames::decode);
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
            seen(c, observed, replace(c, observed));
            if (inTransaction) execute(c, RELEASE);
        } catch (SQLException | RuntimeException failure) {
            LOG.warnf(failure, "Ticket titles were not stored, for example of work item %s", observed.keySet().iterator().next());
            if (inTransaction) execute(c, UNDO);
        }
    }

    /** @param unchanged the rows whose values {@link #replace} left as they are */
    private static void seen(Connection c, Map<String, TicketTitle> observed, Map<String, KeptTicket> unchanged) throws SQLException {
        List<String> ids = List.copyOf(observed.keySet());
        List<Instant> titles = new ArrayList<>();
        List<Instant> labels = new ArrayList<>();
        for (String id : ids) {
            TicketTitle read = observed.get(id);
            KeptTicket kept = unchanged.get(id);
            titles.add(kept != null && kept.title().takes(KeptTicket.titleIn(read), read) ? kept.title().readAt() : null);
            labels.add(kept != null && kept.labels().takes(KeptTicket.labelsIn(read), read) ? kept.labels().readAt() : null);
        }
        try (PreparedStatement ps = c.prepareStatement(SEEN)) {
            ps.setArray(1, c.createArrayOf("text", ids.toArray()));
            ps.setArray(2, times(c, ids.stream().map(id -> observed.get(id).readStartedAt()).toList()));
            ps.setArray(3, times(c, titles));
            ps.setArray(4, times(c, labels));
            ps.setArray(5, c.createArrayOf("text", ids.toArray()));
            ps.executeUpdate();
        }
    }

    private static Array times(Connection c, List<Instant> times) throws SQLException {
        return c.createArrayOf("text", times.stream().map(time -> Objects.toString(time, null)).toArray());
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
     *
     * @return the rows that already have what was observed, or that keep what a newer read gave
     */
    private Map<String, KeptTicket> replace(Connection c, Map<String, TicketTitle> observed) throws SQLException {
        Map<String, KeptTicket> unchanged = stored(c, observed.keySet(), READ);
        Set<String> behind = new HashSet<>();
        for (Map.Entry<String, KeptTicket> entry : unchanged.entrySet()) {
            if (entry.getValue().changesWith(observed.get(entry.getKey()))) behind.add(entry.getKey());
        }
        if (behind.isEmpty()) return unchanged;
        unchanged.keySet().removeAll(behind);
        for (Map.Entry<String, KeptTicket> entry : stored(c, behind, HOLD).entrySet()) {
            String id = entry.getKey();
            if (entry.getValue().changesWith(observed.get(id))) write(c, id, after(id, entry.getValue(), observed.get(id)));
            else unchanged.put(id, entry.getValue());
        }
        return unchanged;
    }

    private KeptTicket after(String id, KeptTicket now, TicketTitle read) {
        String title = KeptTicket.titleIn(read);
        Set<String> labels = KeptTicket.labelsIn(read);
        return new KeptTicket(
                now.title().after(title, read, () -> encryption.encrypt(title.getBytes(StandardCharsets.UTF_8), aad(id))),
                now.labels().after(labels, read, () -> encryption.encrypt(LabelNames.encode(labels), labelsAad(id))));
    }

    private static void write(Connection c, String id, KeptTicket next) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(WRITE)) {
            ps.setBytes(1, next.title().ciphertext());
            ps.setTimestamp(2, timestamp(next.title().changedAt()));
            ps.setTimestamp(3, timestamp(next.title().readAt()));
            ps.setBytes(4, next.labels().ciphertext());
            ps.setTimestamp(5, timestamp(next.labels().changedAt()));
            ps.setTimestamp(6, timestamp(next.labels().readAt()));
            ps.setString(7, id);
            ps.executeUpdate();
        }
    }

    private static Timestamp timestamp(Instant time) {
        return time == null ? null : Timestamp.from(time);
    }

    private static Instant instant(Timestamp time) {
        return time == null ? null : time.toInstant();
    }

    /** The rows that exist, also those with no title yet. */
    private Map<String, KeptTicket> stored(Connection c, Collection<String> ids, String select) throws SQLException {
        Map<String, KeptTicket> stored = new HashMap<>();
        List<Unreadable> unreadable = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(select)) {
            ps.setArray(1, c.createArrayOf("text", ids.toArray()));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) stored.put(rs.getString(1), stored(rs, unreadable));
            }
        }
        report(unreadable);
        return stored;
    }

    private KeptTicket stored(ResultSet row, List<Unreadable> unreadable) throws SQLException {
        String id = row.getString(1);
        Sealed title = new Sealed(id, row.getBytes(2), aad(id));
        Sealed labels = new Sealed(id, row.getBytes(5), labelsAad(id));
        return new KeptTicket(
                new KeptTicket.Value<>(title.ciphertext(), open(title, TEXT, unreadable), instant(row.getTimestamp(3)), instant(row.getTimestamp(4))),
                new KeptTicket.Value<>(labels.ciphertext(), open(labels, LabelNames::decode, unreadable), instant(row.getTimestamp(6)), instant(row.getTimestamp(7))));
    }

    /** One encrypted column of the rows that have it. */
    private static Map<String, byte[]> select(Connection c, Collection<String> ids, String select) throws SQLException {
        Map<String, byte[]> column = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(select)) {
            ps.setArray(1, c.createArrayOf("text", ids.toArray()));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) if (rs.getBytes(2) != null) column.put(rs.getString(1), rs.getBytes(2));
            }
        }
        return column;
    }

    private <T> Map<String, T> values(Map<String, byte[]> column, UnaryOperator<String> aad, Reading<T> reading) {
        Map<String, T> values = new HashMap<>();
        List<Unreadable> unreadable = new ArrayList<>();
        for (Map.Entry<String, byte[]> stored : column.entrySet()) {
            String id = stored.getKey();
            T value = open(new Sealed(id, stored.getValue(), aad.apply(id)), reading, unreadable);
            if (value != null) values.put(id, value);
        }
        report(unreadable);
        return values;
    }

    private <T> T open(Sealed sealed, Reading<T> reading, List<Unreadable> unreadable) {
        if (sealed.ciphertext() == null) return null;
        try {
            return reading.of(encryption.decrypt(sealed.ciphertext(), sealed.aad()));
        } catch (IllegalStateException failure) {
            unreadable.add(new Unreadable(sealed.id(), failure));
            return null;
        }
    }

    /** One line for a whole page, with the first failure and its id. */
    private static void report(List<Unreadable> unreadable) {
        if (!unreadable.isEmpty()) LOG.warnf(unreadable.getFirst().cause(),
                "A stored ticket title or label list cannot be read, for example of work item %s", unreadable.getFirst().id());
    }
}
