package dev.codespire.orchestrator.pipeline;

import dev.codespire.orchestrator.pipeline.AgentFanOut.Answer;
import dev.codespire.orchestrator.pipeline.AgentFanOut.Entry;
import dev.codespire.orchestrator.pipeline.AgentFanOut.FanOutKey;
import dev.codespire.orchestrator.pipeline.AgentFanOut.Recorded;
import dev.codespire.orchestrator.pipeline.AgentFanOut.Silence;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static dev.codespire.orchestrator.pipeline.FanOutSql.bindKey;

/**
 * The entries of a review's fan-out (review agents, increment 2, V130 {@code review_agent_call}): an entry is sent once
 * ({@link #markDispatched} after the send), answered or failed once per attempt, sent again once after a retryable
 * failure, replayed once when silent past the deadline, and failed a lease after that replay (or at the ceiling). The
 * fan-out row itself is {@link AgentFanOutStore}'s.
 */
@ApplicationScoped
public class AgentCallStore {

    /** Dispatches per entry: the first, and one more after a retryable failure. */
    static final int MAX_ATTEMPTS = 2;

    @Inject
    DataSource dataSource;

    private FanOutSql sql() {
        return new FanOutSql(dataSource);
    }

    /** Entries never sent, or due for their second dispatch at {@code now}. */
    public List<Entry> undispatched(FanOutKey key, Instant now) {
        List<Entry> entries = new ArrayList<>();
        return sql().query(key.reviewId(), """
                SELECT agent, attempt FROM review_agent_call
                 WHERE review_id = ? AND commit_sha = ? AND run = ? AND state = 'OUTSTANDING' AND dispatched_at IS NULL
                   AND (retry_at IS NULL OR retry_at <= ?)
                 ORDER BY agent
                """, ps -> {
            bindKey(ps, key, 1);
            ps.setTimestamp(4, Timestamp.from(now));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    entries.add(new Entry(rs.getString(1), rs.getInt(2)));
                }
            }
            return entries;
        });
    }

    /** The entry's command was sent {@code at}: it is never sent again by a redelivery, only by the silence rule. */
    public void markDispatched(FanOutKey key, String agent, Instant at) {
        sql().query(key.reviewId(), "UPDATE review_agent_call SET dispatched_at = ? WHERE review_id = ?"
                + " AND commit_sha = ? AND run = ? AND agent = ? AND state = 'OUTSTANDING'", ps -> {
            ps.setTimestamp(1, Timestamp.from(at));
            bindKey(ps, key, 2);
            ps.setString(5, agent);
            return ps.executeUpdate();
        });
    }

    /** The entry did not finish, for {@code reason}; an entry already settled keeps its state. */
    public void fail(FanOutKey key, String agent, String reason) {
        sql().query(key.reviewId(), "UPDATE review_agent_call SET state = 'FAILED', failure = ? WHERE review_id = ?"
                + " AND commit_sha = ? AND run = ? AND agent = ? AND state = 'OUTSTANDING'", ps -> {
            ps.setString(1, reason);
            bindKey(ps, key, 2);
            ps.setString(5, agent);
            return ps.executeUpdate();
        });
    }

    /**
     * Applies one answer of the entry's current attempt: answered; or, for a retryable failure before the last
     * attempt, OUTSTANDING again with the next attempt due at {@code retryAt}; or failed.
     */
    public Recorded answer(FanOutKey key, Answer answer, Instant retryAt) {
        String current = "WHERE review_id = ? AND commit_sha = ? AND run = ? AND agent = ? AND state = 'OUTSTANDING'"
                + " AND attempt = ?";
        if (answer.failure() == null) {
            return changed(key, answer, new Update("UPDATE review_agent_call SET state = 'ANSWERED', retry_at = NULL "
                    + current, null)) ? Recorded.ANSWERED : Recorded.IGNORED;
        }
        if (answer.retryable() && answer.attempt() < MAX_ATTEMPTS && changed(key, answer, new Update(
                "UPDATE review_agent_call SET attempt = attempt + 1, dispatched_at = NULL, resent_at = NULL,"
                        + " replayed_at = NULL, retry_at = ? " + current,
                Timestamp.from(retryAt)))) {
            return Recorded.RETRYING;
        }
        return changed(key, answer, new Update("UPDATE review_agent_call SET state = 'FAILED', failure = ? " + current,
                answer.failure())) ? Recorded.FAILED : Recorded.IGNORED;
    }

    /** One of {@link #answer}'s updates: {@code first}, when not null, is its first parameter. */
    private record Update(String sql, Object first) {
    }

    private boolean changed(FanOutKey key, Answer answer, Update update) {
        return sql().query(key.reviewId(), update.sql(), ps -> {
            int at = 1;
            if (update.first() != null) {
                ps.setObject(at++, update.first());
            }
            bindKey(ps, key, at);
            ps.setString(at + 3, answer.agent());
            ps.setInt(at + 4, answer.attempt());
            return ps.executeUpdate();
        }) == 1;
    }

    /**
     * Entries sent but never answered, of a fan-out near but not past its deadline, whose last send's claim has ended:
     * the sweep sends each again through the spend gate. Past the deadline only {@link #unreplayed} recovers an entry.
     */
    public List<Entry> silent(FanOutKey key, Silence silence) {
        List<Entry> entries = new ArrayList<>();
        return sql().query(key.reviewId(), """
                SELECT c.agent, c.attempt FROM review_agent_call c JOIN review_agent_fanout f
                    ON f.review_id = c.review_id AND f.commit_sha = c.commit_sha AND f.run = c.run
                 WHERE c.review_id = ? AND c.commit_sha = ? AND c.run = ? AND c.state = 'OUTSTANDING'
                   AND c.dispatched_at IS NOT NULL AND COALESCE(c.resent_at, c.dispatched_at) <= ? AND f.deadline_at <= ?
                   AND f.deadline_at > ?
                 ORDER BY c.agent
                """, ps -> {
            bindKey(ps, key, 1);
            ps.setTimestamp(4, Timestamp.from(silence.resendSince()));
            ps.setTimestamp(5, Timestamp.from(silence.resendWindow()));
            ps.setTimestamp(6, Timestamp.from(silence.now()));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    entries.add(new Entry(rs.getString(1), rs.getInt(2)));
                }
            }
            return entries;
        });
    }

    /**
     * Entries sent but never answered, of a fan-out a lease past its deadline (no call can store an answer any more),
     * never replayed this attempt, or replayed a lease ago with no answer and short of the ceiling: the sweep sends each a
     * replay-only command, which needs no spend gate. A replay is a send, not a delivery, so a lost one is sent again.
     */
    public List<Entry> unreplayed(FanOutKey key, Silence silence) {
        List<Entry> entries = new ArrayList<>();
        return sql().query(key.reviewId(), """
                SELECT c.agent, c.attempt FROM review_agent_call c JOIN review_agent_fanout f
                    ON f.review_id = c.review_id AND f.commit_sha = c.commit_sha AND f.run = c.run
                 WHERE c.review_id = ? AND c.commit_sha = ? AND c.run = ? AND c.state = 'OUTSTANDING'
                   AND c.dispatched_at IS NOT NULL AND f.deadline_at <= ?
                   AND (c.replayed_at IS NULL OR (c.replayed_at <= ? AND f.deadline_at > ?))
                 ORDER BY c.agent
                """, ps -> {
            bindKey(ps, key, 1);
            ps.setTimestamp(4, Timestamp.from(silence.replayFrom()));
            ps.setTimestamp(5, Timestamp.from(silence.replayAnsweredBy()));
            ps.setTimestamp(6, Timestamp.from(silence.ceilingDeadline()));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    entries.add(new Entry(rs.getString(1), rs.getInt(2)));
                }
            }
            return entries;
        });
    }

    /** The entry's replay-only command was sent {@code at}: another follows a lease later while it stays silent. */
    public void markReplayed(FanOutKey key, String agent, Instant at) {
        sql().query(key.reviewId(), "UPDATE review_agent_call SET replayed_at = ? WHERE review_id = ? AND commit_sha = ?"
                + " AND run = ? AND agent = ? AND state = 'OUTSTANDING'", ps -> {
            ps.setTimestamp(1, Timestamp.from(at));
            bindKey(ps, key, 2);
            ps.setString(5, agent);
            return ps.executeUpdate();
        });
    }

    /** The silent entry's command was sent again {@code at}: its next re-send waits for another lease. */
    public void markResent(FanOutKey key, String agent, Instant at) {
        sql().query(key.reviewId(), "UPDATE review_agent_call SET resent_at = ? WHERE review_id = ? AND commit_sha = ?"
                + " AND run = ? AND agent = ?", ps -> {
            ps.setTimestamp(1, Timestamp.from(at));
            bindKey(ps, key, 2);
            ps.setString(5, agent);
            return ps.executeUpdate();
        });
    }

    /**
     * Past the deadline, fails every entry still outstanding that nothing can still answer: never sent; or past the
     * ceiling with its last replay a lease ago; or never replayed (no replay could be sent) a lease past the ceiling.
     * The number failed.
     */
    public int failPastDeadline(FanOutKey key, Silence silence, String reason) {
        return sql().query(key.reviewId(), """
                UPDATE review_agent_call c SET state = 'FAILED', failure = ?
                  FROM review_agent_fanout f
                 WHERE f.review_id = c.review_id AND f.commit_sha = c.commit_sha AND f.run = c.run
                   AND c.review_id = ? AND c.commit_sha = ? AND c.run = ? AND c.state = 'OUTSTANDING' AND f.deadline_at <= ?
                   AND (c.dispatched_at IS NULL OR (c.replayed_at <= ? AND f.deadline_at <= ?)
                        OR (c.replayed_at IS NULL AND f.deadline_at <= ?))
                """, ps -> {
            ps.setString(1, reason);
            bindKey(ps, key, 2);
            ps.setTimestamp(5, Timestamp.from(silence.now()));
            ps.setTimestamp(6, Timestamp.from(silence.replayAnsweredBy()));
            ps.setTimestamp(7, Timestamp.from(silence.ceilingDeadline()));
            ps.setTimestamp(8, Timestamp.from(silence.unreplayedCeilingDeadline()));
            return ps.executeUpdate();
        });
    }
}
