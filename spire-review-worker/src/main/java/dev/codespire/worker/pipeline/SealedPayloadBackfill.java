package dev.codespire.worker.pipeline;

import dev.codespire.encryption.EncryptionService;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Seals the review payloads stored in plain text before {@link SealedPayloads} existed (artyomsv/code-spire#529).
 *
 * <p>Only rows posted more than a day ago, past any ack age: a newer row may still be read by a round in flight or by
 * an older worker during a rolling deploy, and that worker cannot open a sealed row. Rows age into a later sweep. The
 * rows are chosen by key ({@link SealedPayloads#SQL_KEYS}), never by content: free-text rows such as harness rule
 * notes may start with a bracket too. Each update is conditional on the value it read, so two workers never seal one
 * row twice. A failure is logged and the next sweep tries again; a plain row still reads meanwhile.
 */
@ApplicationScoped
public class SealedPayloadBackfill {

    private static final Logger LOG = Logger.getLogger(SealedPayloadBackfill.class);
    static final int BATCH = 500;
    static final int MAX_BATCHES = 20;

    private static final String SELECT = "SELECT review_id, commit, anchor_key, posted_ref FROM comment_idempotency "
            + "WHERE " + SealedPayloads.SQL_KEYS + " AND (posted_ref LIKE '{%' OR posted_ref LIKE '[%') "
            + "AND posted_at < now() - interval '1 day' LIMIT " + BATCH;
    private static final String UPDATE = "UPDATE comment_idempotency SET posted_ref = ? "
            + "WHERE review_id = ? AND commit = ? AND anchor_key = ? AND posted_ref = ?";

    @Inject
    DataSource dataSource;

    @Inject
    EncryptionService encryption;

    @Scheduled(every = "6h", delayed = "2m", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void sweep() {
        try {
            int sealed = run();
            if (sealed > 0) {
                LOG.infof("Sealed %d review payloads stored in plain text", sealed);
            }
        } catch (IllegalStateException failed) { // plain rows still read; the next sweep tries again
            LOG.errorf(failed, "Sealing the stored review payloads failed; the next sweep tries again");
        }
    }

    /** Seals up to {@link #MAX_BATCHES} batches; returns how many rows it sealed. */
    int run() {
        SealedPayloads sealing = new SealedPayloads(encryption);
        int total = 0;
        for (int batch = 0; batch < MAX_BATCHES; batch++) {
            List<Row> rows = plainRows();
            int sealed = seal(rows, sealing);
            total += sealed;
            if (rows.size() < BATCH || sealed == 0) {
                break;
            }
        }
        return total;
    }

    private List<Row> plainRows() {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(SELECT);
             ResultSet rs = ps.executeQuery()) {
            List<Row> rows = new ArrayList<>();
            while (rs.next()) {
                rows.add(new Row(new CommentIdempotencyStore.Slot(rs.getString(1), rs.getString(2), rs.getString(3)),
                        rs.getString(4)));
            }
            return rows;
        } catch (SQLException e) {
            throw new IllegalStateException("Could not read the plain review payloads of comment_idempotency", e);
        }
    }

    private int seal(List<Row> rows, SealedPayloads sealing) {
        int sealed = 0;
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(UPDATE)) {
            for (Row row : rows) {
                ps.setString(1, sealing.sealed(row.slot(), row.plain()));
                ps.setString(2, row.slot().reviewId());
                ps.setString(3, row.slot().commit());
                ps.setString(4, row.slot().anchorKey());
                ps.setString(5, row.plain());
                sealed += ps.executeUpdate();
            }
            return sealed;
        } catch (SQLException e) {
            throw new IllegalStateException("Could not seal the review payloads of comment_idempotency", e);
        }
    }

    /** A payload row still in plain text. */
    private record Row(CommentIdempotencyStore.Slot slot, String plain) {
    }
}
