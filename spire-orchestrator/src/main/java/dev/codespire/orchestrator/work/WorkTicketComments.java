package dev.codespire.orchestrator.work;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.UUID;

/**
 * Queues the comments that are bound to a fact rather than to the item's phase: a written draft and the reply to a
 * refused command. Each goes into {@link WorkSourceEffects}' outbox on the caller's connection, inside the transaction
 * that records the fact, under an id made from the fact, so a redelivery finds its row and adds none.
 */
@ApplicationScoped
public class WorkTicketComments {
    @Inject WorkSourceEffects effects;

    /** A written artifact's comment: the item, the draft attempt that wrote it, and what to post. */
    record Draft(String itemId, UUID attempt, WorkSourceEffects.Intent comment) {}

    /** The reply to a refused command: the item, the delivery and the comment it answers, and what to post. */
    record Reply(String itemId, String channel, String delivery, String commentId, WorkSourceEffects.Intent comment) {}

    /** @param answers the comment a reply answers; null for a draft */
    private record Row(UUID id, String itemId, String effectClass, String answers, WorkSourceEffects.Intent comment) {}

    void draft(Connection c, Draft draft) throws SQLException {
        insert(c, new Row(WorkSourceEffects.draftId(draft.attempt()), draft.itemId(), WorkSourceEffects.DRAFT, null, draft.comment()));
    }

    void reply(Connection c, Reply reply) throws SQLException {
        UUID id = replyId(reply.itemId(), reply.channel(), reply.delivery());
        insert(c, new Row(id, reply.itemId(), WorkSourceEffects.REPLY, reply.commentId(), reply.comment()));
    }

    /** One reply per delivery. */
    static UUID replyId(String itemId, String channel, String delivery) {
        return UUID.nameUUIDFromBytes(("command-reply:" + itemId + ":" + channel + ":" + delivery).getBytes(StandardCharsets.UTF_8));
    }

    private void insert(Connection c, Row row) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                INSERT INTO work_tracker_outbox(effect_id,work_item_id,generation,item_revision,phase,payload,effect_class,reply_comment_id)
                SELECT ?,id,generation,revision,phase,?,?,? FROM work_item WHERE id=?
                ON CONFLICT(effect_id) DO NOTHING
                """)) {
            ps.setObject(1, row.id());
            ps.setBytes(2, effects.encode(row.id(), row.comment()));
            ps.setString(3, row.effectClass());
            ps.setString(4, row.answers());
            ps.setString(5, row.itemId());
            ps.executeUpdate();
        }
    }
}
