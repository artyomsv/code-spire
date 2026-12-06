package dev.codespire.orchestrator.pipeline;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.event.IntegrationEvent.AgentsPlanned;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.ReviewAgents;
import dev.codespire.contract.review.ReviewDepth;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.pipeline.AgentFanOut.Answer;
import dev.codespire.orchestrator.pipeline.AgentFanOut.Entry;
import dev.codespire.orchestrator.pipeline.AgentFanOut.Failed;
import dev.codespire.orchestrator.pipeline.AgentFanOut.FanOutKey;
import dev.codespire.orchestrator.pipeline.AgentFanOut.Held;
import dev.codespire.orchestrator.pipeline.AgentFanOut.MergeReady;
import dev.codespire.orchestrator.pipeline.AgentFanOut.Recorded;
import dev.codespire.orchestrator.repository.AgentFailurePolicy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * A review's separate agent calls while they answer (review agents, increment 2, V130): one fan-out row per review,
 * commit and run, and one call row per entry ({@code ""} is the combined group). An entry is sent once
 * ({@link #markDispatched} after the send), answered or failed once per attempt, sent again once after a retryable
 * failure, and the merge is claimed only when no entry is outstanding, with a lease so a lost {@code MergeFindings} is
 * sent again. The row is closed after the merged review was posted. Every statement fails loudly: the saga's consumer
 * then dead-letters the event for a replay, or the sweep tries again.
 */
@ApplicationScoped
public class AgentFanOutStore {

    /** Dispatches per entry: the first, and one more after a retryable failure. */
    static final int MAX_ATTEMPTS = 2;

    /** How long a sent {@code MergeFindings} may take before the sweep sends it again. */
    static final long MERGE_LEASE_SECONDS = 120;

    @Inject
    DataSource dataSource;

    @Inject
    EncryptionService encryption;

    @Inject
    ObjectMapper mapper;

    /** Opens the fan-out with one OUTSTANDING entry per planned agent; true when this call opened it. */
    public boolean open(AgentsPlanned planned, AgentFailurePolicy policy, Instant deadline) {
        AgentFanOutRows.Opening opening = new AgentFanOutRows.Opening(planned, policy, deadline,
                writeVerdicts(planned.reviewId(), planned.verdicts()));
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                boolean opened = AgentFanOutRows.insert(c, opening);
                c.commit();
                return opened;
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Could not open the agent fan-out of " + planned.reviewId(), e);
        }
    }

    /** The fan-out's shared part; empty once it was closed. */
    public Optional<Held> held(FanOutKey key) {
        return query(key.reviewId(), """
                SELECT pr_id, context_ref, depth, max_repo_agents, verdicts, agent_failure, deadline_at
                  FROM review_agent_fanout WHERE review_id = ? AND commit_sha = ? AND run = ?
                """, ps -> {
            bindKey(ps, key, 1);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(heldOf(key, rs)) : Optional.empty();
            }
        });
    }

    private Held heldOf(FanOutKey key, ResultSet rs) throws SQLException {
        ReviewAgents agents = new ReviewAgents(key.run(), ReviewDepth.valueOf(rs.getString(3)), rs.getInt(4));
        return new Held(key, rs.getLong(1), rs.getString(2), agents, readVerdicts(key.reviewId(), rs.getString(5)),
                AgentFailurePolicy.valueOf(rs.getString(6)), rs.getTimestamp(7).toInstant());
    }

    /** Entries never sent, or due for their second dispatch at {@code now}. */
    public List<Entry> undispatched(FanOutKey key, Instant now) {
        List<Entry> entries = new ArrayList<>();
        return query(key.reviewId(), """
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
        query(key.reviewId(), "UPDATE review_agent_call SET dispatched_at = now() WHERE review_id = ? AND commit_sha = ? AND run = ?"
                + " AND agent = ? AND state = 'OUTSTANDING'", ps -> {
            bindKey(ps, key, 1);
            ps.setString(4, agent);
            return ps.executeUpdate();
        });
    }

    /** The entry did not finish, for {@code reason}; an entry already settled keeps its state. */
    public void fail(FanOutKey key, String agent, String reason) {
        query(key.reviewId(), "UPDATE review_agent_call SET state = 'FAILED', failure = ? WHERE review_id = ? AND commit_sha = ?"
                + " AND run = ? AND agent = ? AND state = 'OUTSTANDING'", ps -> {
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
        return query(key.reviewId(), update.sql(), ps -> {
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

    /** Every entry still outstanding at the deadline fails with {@code reason}; the number failed. */
    public int failPastDeadline(FanOutKey key, Instant now, String reason) {
        return query(key.reviewId(), """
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

    /**
     * The merge, when every entry has settled and no {@code MergeFindings} was sent within the lease; the row is
     * leased again, so only one caller sends it until the lease passes.
     */
    public Optional<MergeReady> claimMerge(FanOutKey key, Instant now) {
        boolean claimed = query(key.reviewId(), """
                UPDATE review_agent_fanout f SET merge_sent_at = ?
                 WHERE f.review_id = ? AND f.commit_sha = ? AND f.run = ?
                   AND (f.merge_sent_at IS NULL OR f.merge_sent_at <= ?)
                   AND NOT EXISTS (SELECT 1 FROM review_agent_call c WHERE c.review_id = f.review_id
                                   AND c.commit_sha = f.commit_sha AND c.run = f.run AND c.state = 'OUTSTANDING')
                """, ps -> {
            ps.setTimestamp(1, Timestamp.from(now));
            bindKey(ps, key, 2);
            ps.setTimestamp(5, Timestamp.from(now.minusSeconds(MERGE_LEASE_SECONDS)));
            return ps.executeUpdate() == 1;
        });
        return claimed ? held(key).map(this::settled) : Optional.empty();
    }

    private MergeReady settled(Held held) {
        List<String> answered = new ArrayList<>();
        List<Failed> failed = new ArrayList<>();
        query(held.key().reviewId(), "SELECT agent, state, failure FROM review_agent_call WHERE review_id = ? AND commit_sha = ?"
                + " AND run = ? ORDER BY agent", ps -> {
            bindKey(ps, held.key(), 1);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if ("ANSWERED".equals(rs.getString(2))) {
                        answered.add(rs.getString(1));
                    } else {
                        failed.add(new Failed(rs.getString(1), rs.getString(3)));
                    }
                }
            }
            return answered.size();
        });
        return new MergeReady(held, answered, failed);
    }

    /** Every open fan-out, for the sweep; there are as many as reviews whose agents are answering. */
    public List<FanOutKey> keys() {
        List<FanOutKey> keys = new ArrayList<>();
        return query("the open fan-outs", "SELECT review_id, commit_sha, run FROM review_agent_fanout ORDER BY created_at",
                ps -> {
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            keys.add(new FanOutKey(rs.getString(1), rs.getString(2), rs.getInt(3)));
                        }
                    }
                    return keys;
                });
    }

    public boolean isOpen(FanOutKey key) {
        return query(key.reviewId(), "SELECT 1 FROM review_agent_fanout WHERE review_id = ? AND commit_sha = ? AND run = ?", ps -> {
            bindKey(ps, key, 1);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        });
    }

    /** The fan-out is over (posted, failed, or an earlier run's): its row and its entries go. */
    public void close(FanOutKey key) {
        query(key.reviewId(), "DELETE FROM review_agent_fanout WHERE review_id = ? AND commit_sha = ? AND run = ?", ps -> {
            bindKey(ps, key, 1);
            return ps.executeUpdate();
        });
    }

    /** One statement's work: binds and runs it, and answers what it found. */
    private interface Work<T> {
        T on(PreparedStatement ps) throws SQLException;
    }

    private <T> T query(String about, String sql, Work<T> work) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            return work.on(ps);
        } catch (SQLException e) {
            throw new IllegalStateException("Agent fan-out statement failed for " + about, e);
        }
    }

    private static void bindKey(PreparedStatement ps, FanOutKey key, int first) throws SQLException {
        ps.setString(first, key.reviewId());
        ps.setString(first + 1, key.commit());
        ps.setInt(first + 2, key.run());
    }

    /** The reconcile's verdicts quote prior findings: stored encrypted, AAD = reviewId, as every stored finding is. */
    private String writeVerdicts(String reviewId, List<FindingVerdict> verdicts) {
        try {
            return encryption.encryptString(mapper.writeValueAsString(verdicts), reviewId);
        } catch (JsonProcessingException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private List<FindingVerdict> readVerdicts(String reviewId, String stored) {
        try {
            return mapper.readValue(encryption.decryptString(stored, reviewId), VERDICTS);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("The stored verdicts of " + reviewId + " could not be read", e);
        }
    }

    private static final TypeReference<List<FindingVerdict>> VERDICTS = new TypeReference<>() {
    };
}
