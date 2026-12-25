package dev.codespire.orchestrator.work;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

/**
 * The commands a comment offers for one decision, kept apart from the rest of the comment. A comment waits in the outbox,
 * and the decision can be answered, replaced or end meanwhile. So the outbox adds this text only when it sends the
 * comment, and only while this version of the decision is open (artyomsv/code-spire#621).
 */
record WorkInvitation(UUID gateId, long version, String text) {

    /** On the claim's connection, with the item's row locked: no answer can commit between this read and the claim. */
    boolean stands(Connection c, String itemId, Instant now) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT 1 FROM work_item_gate
                WHERE id=? AND work_item_id=? AND version=? AND state='OPEN' AND (expires_at IS NULL OR expires_at>?)
                """)) {
            ps.setObject(1, gateId);
            ps.setString(2, itemId);
            ps.setLong(3, version);
            ps.setTimestamp(4, Timestamp.from(now));
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }
}
