package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.CheckReruns.Answer;
import dev.codespire.contract.port.CheckReruns.Possible;
import dev.codespire.contract.port.CheckReruns.Run;
import dev.codespire.contract.port.CheckReruns.State;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.settings.AutomaticRestartSettings;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * Runs failed checks again when none of them names a place in the code, a download that failed for example
 * (artyomsv/code-spire#788). A green result starts the skipped review by itself, as after a person's re-run. The checks run
 * with the FACTORY account, which is the one that may write.
 */
@ApplicationScoped
public class WorkCheckReruns {
    /** Why the item waits while the checks run again. */
    static final String RUNNING = "review_checks_run_again";
    /** For each review attempt of the item. A check that fails three times in a row is not a short fault. */
    static final int TRIES = 2;
    /** The forge can still show the old result for a moment after it took the request. */
    static final Duration PAUSE = Duration.ofMinutes(2);
    private static final Logger LOG = Logger.getLogger(WorkCheckReruns.class);

    @Inject DataSource dataSource;
    @Inject WorkLandTargets targets;

    /**
     * What a decision about a rerun rests on besides the forge; read again under the locks.
     *
     * @param used the tries made
     * @param refused whether the forge refused a run for good
     * @param fresh whether a run can have started within {@link #PAUSE}
     * @param restarts whether a skipped review starts by itself when its checks turn green (Settings → General)
     */
    record Tries(int used, boolean refused, boolean fresh, boolean restarts) {}

    Tries of(UUID attempt) {
        try (Connection c = dataSource.getConnection()) {
            return of(c, attempt);
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    static Tries of(Connection c, UUID attempt) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT count(*), COALESCE(bool_or(state IN ('refused','partly_refused')),false),
                       COALESCE(bool_or(state<>'refused' AND asked_at > now() - make_interval(secs => ?)),false)
                  FROM work_check_rerun WHERE attempt_id=?
                """)) {
            ps.setLong(1, PAUSE.toSeconds());
            ps.setObject(2, attempt);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return new Tries(rs.getInt(1), rs.getBoolean(2), rs.getBoolean(3), AutomaticRestartSettings.restartsSkipped(c));
            }
        }
    }

    /**
     * What to run again now. Throws when the forge does not answer, so nothing is decided on that. With the restart of
     * skipped reviews off nothing runs again: green checks would start no review.
     */
    Possible next(WorkItemEvent item, List<FailedCheck> red, Tries tries) {
        if (tries.refused()) return Possible.not(State.REFUSED);
        if (tries.used() >= TRIES || !tries.restarts()) return Possible.not(State.IMPOSSIBLE);
        WorkLandTarget target = targets.of(item);
        return target == null ? Possible.not(State.IMPOSSIBLE)
                : target.lander().checkReruns().possible(target.repo(), item.progress().execution().head(), red);
    }

    /** The try after {@code seen}, in the caller's transaction under the item lock, where {@code seen} was compared again. */
    void claim(Connection c, WorkItemEvent item, Tries seen) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO work_check_rerun(attempt_id,try,work_item_id,head_commit,state) VALUES (?,?,?,?,'asked')")) {
            ps.setObject(1, item.progress().attemptId());
            ps.setInt(2, seen.used() + 1);
            ps.setString(3, item.workItemId());
            ps.setString(4, item.progress().execution().head());
            ps.executeUpdate();
        }
    }

    /** Sends the claimed try {@code number}, after its transaction. A lost answer leaves it as asked: it counts, and the next look decides. */
    void start(WorkItemEvent item, List<Run> runs, int number) {
        WorkLandTarget target = targets.of(item);
        Answer answer = target == null ? Answer.REFUSED : target.lander().checkReruns().start(target.repo(), runs);
        LOG.infof("work item %s: no failed check names a place in the code, so %d CI run(s) of %s were asked to run again (%s)",
                item.workItemId(), runs.size(), item.progress().execution().head(), answer);
        if (answer != Answer.FAILED) record(item.progress().attemptId(), number, answer.name().toLowerCase(Locale.ROOT));
    }

    private void record(UUID attempt, int number, String state) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "UPDATE work_check_rerun SET state=? WHERE attempt_id=? AND try=?")) {
            ps.setString(1, state);
            ps.setObject(2, attempt);
            ps.setInt(3, number);
            ps.executeUpdate();
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }
}
