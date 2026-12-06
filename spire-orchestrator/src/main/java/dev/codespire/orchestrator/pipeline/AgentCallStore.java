package dev.codespire.orchestrator.pipeline;

import dev.codespire.orchestrator.pipeline.AgentFanOut.Answer;
import dev.codespire.orchestrator.pipeline.AgentFanOut.Entry;
import dev.codespire.orchestrator.pipeline.AgentFanOut.FanOutKey;
import dev.codespire.orchestrator.pipeline.AgentFanOut.Recorded;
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
 * failure, and failed at the fan-out's deadline. The fan-out row itself is {@link AgentFanOutStore}'s.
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

    /** The entry's command was sent: it is never sent again by a redelivery or the sweep. */
    public void markDispatched(FanOutKey key, String agent) {
        sql().query(key.reviewId(), "UPDATE review_agent_call SET dispatched_at = now() WHERE review_id = ?"
                + " AND commit_sha = ? AND run = ? AND agent = ? AND state = 'OUTSTANDING'", ps -> {
            bindKey(ps, key, 1);
            ps.setString(4, agent);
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
                "UPDATE review_agent_call SET attempt = attempt + 1, dispatched_at = NULL, retry_at = ? " + current,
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
     * Entries sent but never answered and never sent again, of a fan-out whose deadline is at or before
     * {@code deadlineBy}: the sweep sends each once more, so a stored answer whose event was lost is replayed.
     */
    public List<Entry> silent(FanOutKey key, Instant deadlineBy) {
        List<Entry> entries = new ArrayList<>();
        return sql().query(key.reviewId(), """
                SELECT c.agent, c.attempt FROM review_agent_call c JOIN review_agent_fanout f
                    ON f.review_id = c.review_id AND f.commit_sha = c.commit_sha AND f.run = c.run
                 WHERE c.review_id = ? AND c.commit_sha = ? AND c.run = ? AND c.state = 'OUTSTANDING'
                   AND c.dispatched_at IS NOT NULL AND c.resent_at IS NULL AND f.deadline_at <= ?
                 ORDER BY c.agent
                """, ps -> {
            bindKey(ps, key, 1);
            ps.setTimestamp(4, Timestamp.from(deadlineBy));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    entries.add(new Entry(rs.getString(1), rs.getInt(2)));
                }
            }
            return entries;
        });
    }

    /** The silent entry's command was sent once more: it is not sent again. */
    public void markResent(FanOutKey key, String agent) {
        sql().query(key.reviewId(), "UPDATE review_agent_call SET resent_at = now() WHERE review_id = ? AND commit_sha = ?"
                + " AND run = ? AND agent = ?", ps -> {
            bindKey(ps, key, 1);
            ps.setString(4, agent);
            return ps.executeUpdate();
        });
    }

    /** Every entry still outstanding at the deadline fails with {@code reason}; the number failed. */
    public int failPastDeadline(FanOutKey key, Instant now, String reason) {
        return sql().query(key.reviewId(), """
                UPDATE review_agent_call c SET state = 'FAILED', failure = ?
                  FROM review_agent_fanout f
                 WHERE f.review_id = c.review_id AND f.commit_sha = c.commit_sha AND f.run = c.run
                   AND c.review_id = ? AND c.commit_sha = ? AND c.run = ? AND c.state = 'OUTSTANDING' AND f.deadline_at <= ?
                """, ps -> {
            ps.setString(1, reason);
            bindKey(ps, key, 2);
            ps.setTimestamp(5, Timestamp.from(now));
            return ps.executeUpdate();
        });
    }
}
