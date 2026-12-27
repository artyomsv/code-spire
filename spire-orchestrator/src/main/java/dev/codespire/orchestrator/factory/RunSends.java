package dev.codespire.orchestrator.factory;

import dev.codespire.contract.event.RunWorkHeldElsewhere;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import javax.sql.DataSource;

/**
 * What the broker or a run worker said about one send of a work item's build (artyomsv/code-spire#680). The same run is sent
 * again after a run worker gave it back, and an answer to the send before can still come. So each write here names its send: it
 * changes the row of the run only while that send is the last one.
 */
@ApplicationScoped
public class RunSends {

    /** Two binds. Null in the answer to a command of an older version: nobody knows which send that was, so it counts for any. */
    private static final String IS_LAST_SEND = " WHERE run_id = ? AND (CAST(? AS timestamptz) IS NULL OR started_at = CAST(? AS timestamptz))"
            + " AND status = ANY(?)";

    private static final String NEVER_STARTED = "UPDATE factory_run SET status = '" + FactoryRunProjection.FAILED + "', failure_cause = '"
            + FactoryRunProjection.DISPATCH_FAILED + "', failure_detail = ?, ended_at = now()" + IS_LAST_SEND;

    private static final String NOT_KNOWN = "UPDATE factory_run SET status = '" + FactoryRunProjection.DISPATCH_UNCERTAIN
            + "', failure_cause = 'DISPATCH_UNCERTAIN', failure_detail = ?" + IS_LAST_SEND;

    /** An answer, with the states in which a run can still get it. A run that a worker started has its answer already. */
    public enum Answer {
        /** A run worker gave it back before it claimed anything. The next claim of the same run id sends it again from there. */
        GIVEN_BACK(NEVER_STARTED, List.of(FactoryRunProjection.QUEUED, FactoryRunProjection.DISPATCH_UNCERTAIN)),
        /** The broker did not take it. */
        REFUSED(NEVER_STARTED, List.of(FactoryRunProjection.QUEUED)),
        /** Nobody knows whether the broker took it. */
        UNKNOWN(NOT_KNOWN, List.of(FactoryRunProjection.QUEUED));

        private final String sql;
        private final List<String> from;

        Answer(String sql, List<String> from) {
            this.sql = sql;
            this.from = from;
        }
    }

    /** @param at {@code ExecuteWorkRun.dispatchedAt} of the command, or null when that was made by an older version */
    public record Send(String runId, Instant at) {
    }

    @Inject
    DataSource dataSource;

    @Inject
    FactoryRunProjection runs;

    /** @return false when the run does not wait for this answer: a worker has it, it ended, or it was sent again */
    public boolean record(Answer answer, Send send, String detail) {
        Timestamp at = send.at() == null ? null : Timestamp.from(send.at());
        boolean isTaken;
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(answer.sql)) {
            ps.setString(1, detail);
            ps.setString(2, send.runId());
            ps.setTimestamp(3, at);
            ps.setTimestamp(4, at);
            ps.setArray(5, c.createArrayOf("text", answer.from.toArray()));
            isTaken = ps.executeUpdate() == 1;
        } catch (SQLException failure) {
            throw new IllegalStateException("The answer to a send of run " + send.runId() + " could not be recorded", failure);
        }
        if (isTaken) {
            runs.push(send.runId());
        }
        return isTaken;
    }

    /** A run worker said which hosts can read a finished build. Its own row is the truth, and the later look counts. */
    public void heldAt(RunWorkHeldElsewhere said) {
        if (RunPlaces.correct(dataSource, said)) {
            runs.push(said.heldRunId());
        }
    }
}
