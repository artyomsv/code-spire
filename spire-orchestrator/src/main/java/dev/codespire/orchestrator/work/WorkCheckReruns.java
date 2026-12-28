package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.PullRequestLander.CheckRerun;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.port.PullRequestLander.RerunAnswer;
import dev.codespire.contract.work.WorkItemEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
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

    /** @param used the tries made @param refused whether the forge refused one for good @param fresh whether the newest was asked within {@link #PAUSE} */
    record Tries(int used, boolean refused, boolean fresh) {
        boolean another() { return used < TRIES && !refused; }
    }

    Tries of(UUID attempt) {
        try (Connection c = dataSource.getConnection()) {
            return of(c, attempt);
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    private static Tries of(Connection c, UUID attempt) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT count(*), COALESCE(bool_or(state='refused'),false),
                       COALESCE(bool_or(state<>'refused' AND asked_at > now() - make_interval(secs => ?)),false)
                  FROM work_check_rerun WHERE attempt_id=?
                """)) {
            ps.setLong(1, PAUSE.toSeconds());
            ps.setObject(2, attempt);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return new Tries(rs.getInt(1), rs.getBoolean(2), rs.getBoolean(3));
            }
        }
    }

    /** Asks the forge what it could run again. Throws when it does not answer, so nothing is decided on that. */
    CheckRerun possible(WorkItemEvent item, List<FailedCheck> red) {
        WorkLandTarget target = targets.of(item);
        return target == null ? CheckRerun.IMPOSSIBLE : target.lander().rerunOf(target.repo(), item.progress().execution().head(), red);
    }

    /** One more try, in the caller's transaction under the item lock; false when none is left. */
    boolean claim(Connection c, WorkItemEvent item) throws SQLException {
        UUID attempt = item.progress().attemptId();
        Tries tries = of(c, attempt);
        if (!tries.another() || tries.fresh()) return false;
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO work_check_rerun(attempt_id,try,work_item_id,head_commit,state) VALUES (?,?,?,?,'asked')")) {
            ps.setObject(1, attempt);
            ps.setInt(2, tries.used() + 1);
            ps.setString(3, item.workItemId());
            ps.setString(4, item.progress().execution().head());
            return ps.executeUpdate() == 1;
        }
    }

    /** Sends the claimed try, after its transaction. A lost answer leaves it as asked: it counts, and the next look decides. */
    void start(WorkItemEvent item, CheckRerun rerun) {
        WorkLandTarget target = targets.of(item);
        RerunAnswer answer = target == null ? RerunAnswer.REFUSED : target.lander().rerunFailed(target.repo(), rerun.runs());
        LOG.infof("work item %s: no failed check names a place in the code, so %d CI run(s) of %s were asked to run again (%s)",
                item.workItemId(), rerun.runs().size(), item.progress().execution().head(), answer);
        if (answer != RerunAnswer.FAILED) record(item.progress().attemptId(), answer == RerunAnswer.STARTED ? "started" : "refused");
    }

    private void record(UUID attempt, String state) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                UPDATE work_check_rerun SET state=? WHERE attempt_id=?
                   AND try=(SELECT max(try) FROM work_check_rerun WHERE attempt_id=?)
                """)) {
            ps.setString(1, state);
            ps.setObject(2, attempt);
            ps.setObject(3, attempt);
            ps.executeUpdate();
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }
}
