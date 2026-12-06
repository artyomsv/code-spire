package dev.codespire.orchestrator.pipeline;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.event.IntegrationEvent.AgentsPlanned;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.ReviewAgents;
import dev.codespire.contract.review.ReviewDepth;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.pipeline.AgentFanOut.Failed;
import dev.codespire.orchestrator.pipeline.AgentFanOut.FanOutKey;
import dev.codespire.orchestrator.pipeline.AgentFanOut.Held;
import dev.codespire.orchestrator.pipeline.AgentFanOut.MergeReady;
import dev.codespire.orchestrator.repository.AgentFailurePolicy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import static dev.codespire.orchestrator.pipeline.FanOutSql.bindKey;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * A review's separate agent calls while they answer (review agents, increment 2, V130): one fan-out row per review,
 * commit and run, whose entries ({@code ""} is the combined group) are {@link AgentCallStore}'s. The merge is claimed
 * only when no entry is outstanding, with a lease so a lost {@code MergeFindings} is sent again. The row is closed (V133
 * {@code closed_at}), never deleted, once the merged review was handed on: it is the receipt that keeps a redelivered
 * plan from opening the run again, and a closed row is never read as open. Every statement fails loudly: the saga's
 * consumer then dead-letters the event for a replay, or the sweep tries again.
 */
@ApplicationScoped
public class AgentFanOutStore {

    /** How long a sent {@code MergeFindings} may take before the sweep sends it again. */
    static final long MERGE_LEASE_SECONDS = 120;

    @Inject
    DataSource dataSource;

    @Inject
    EncryptionService encryption;

    @Inject
    ObjectMapper mapper;

    private FanOutSql sql() {
        return new FanOutSql(dataSource);
    }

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
        return sql().query(key.reviewId(), """
                SELECT pr_id, context_ref, depth, max_repo_agents, verdicts, agent_failure, deadline_at
                  FROM review_agent_fanout WHERE review_id = ? AND commit_sha = ? AND run = ? AND closed_at IS NULL
                """, ps -> {
            bindKey(ps, key, 1);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(heldOf(key, rs)) : Optional.empty();
            }
        });
    }

    private Held heldOf(FanOutKey key, ResultSet rs) throws SQLException {
        ReviewAgents agents = new ReviewAgents(key.run(), ReviewDepth.valueOf(rs.getString(3)), rs.getInt(4))
                .withSeparateRuns();
        return new Held(key, rs.getLong(1), rs.getString(2), agents, readVerdicts(key.reviewId(), rs.getString(5)),
                AgentFailurePolicy.valueOf(rs.getString(6)), rs.getTimestamp(7).toInstant());
    }

    /**
     * The merge, when every entry has settled and no {@code MergeFindings} was sent within the lease; the row is
     * leased again, so only one caller sends it until the lease passes.
     */
    public Optional<MergeReady> claimMerge(FanOutKey key, Instant now) {
        boolean claimed = sql().query(key.reviewId(), """
                UPDATE review_agent_fanout f SET merge_sent_at = ?
                 WHERE f.review_id = ? AND f.commit_sha = ? AND f.run = ? AND f.closed_at IS NULL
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
        sql().query(held.key().reviewId(), "SELECT agent, state, failure FROM review_agent_call WHERE review_id = ? AND commit_sha = ?"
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
        return sql().query("the open fan-outs", "SELECT review_id, commit_sha, run FROM review_agent_fanout"
                + " WHERE closed_at IS NULL ORDER BY created_at",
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
        return sql().query(key.reviewId(), "SELECT 1 FROM review_agent_fanout WHERE review_id = ? AND commit_sha = ? AND run = ?"
                + " AND closed_at IS NULL", ps -> {
            bindKey(ps, key, 1);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        });
    }

    /**
     * The fan-out is over (handed on, failed, or an earlier run's): the row and its entries stay as its receipt, so a
     * redelivered plan opens nothing (review of PR #502); they go with the review.
     */
    public void close(FanOutKey key) {
        sql().query(key.reviewId(), "UPDATE review_agent_fanout SET closed_at = now() WHERE review_id = ? AND commit_sha = ?"
                + " AND run = ? AND closed_at IS NULL", ps -> {
            bindKey(ps, key, 1);
            return ps.executeUpdate();
        });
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
