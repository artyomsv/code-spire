package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.port.CheckReruns.Answer;
import dev.codespire.contract.port.CheckReruns.Observation;
import dev.codespire.contract.port.CheckReruns.Possible;
import dev.codespire.contract.port.CheckReruns.Run;
import dev.codespire.contract.port.CheckReruns.Settlement;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * Offers the failed review gate one rerun before the factory considers a checks repair
 * (artyomsv/code-spire#788). A green result starts the skipped review by itself, as after a person's re-run. The checks run
 * with the FACTORY account, which is the one that may write.
 */
@ApplicationScoped
public class WorkCheckReruns {
    /** Why the item waits while the checks run again. */
    static final String RUNNING = "review_checks_run_again";
    /** The forge can still show the old result for a moment after it took the request. */
    static final Duration PAUSE = Duration.ofMinutes(2);
    private static final Logger LOG = Logger.getLogger(WorkCheckReruns.class);

    @Inject DataSource dataSource;
    @Inject WorkLandTargets targets;
    @Inject WorkItemStore store;

    record Claim(UUID attempt, int number, String state, boolean fresh, boolean retryDiagnostics, List<String> runIds) {}

    /** The number is for correlation within an attempt. Only matching claims consume this head's allowance. */
    record Tries(List<Claim> claims, int nextNumber, boolean restarts) {
        boolean fresh() { return claims.stream().anyMatch(Claim::fresh); }

        boolean refused(UUID attempt) {
            return claims.stream().filter(row -> row.attempt().equals(attempt))
                    .anyMatch(row -> "refused".equals(row.state()) || "partly_refused".equals(row.state()));
        }

        Tries claimedBy(UUID attempt, List<Run> runs) {
            return new Tries(List.of(new Claim(attempt, nextNumber, "asked", true, true, ids(runs))), nextNumber + 1, restarts);
        }
    }

    Tries of(WorkItemEvent item) {
        try (Connection c = dataSource.getConnection()) {
            return of(c, item, null);
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    private static final String CLAIMS = """
            SELECT attempt_id, try, state, run_ids, state<>'refused' AND asked_at > now() - make_interval(secs => ?) AS fresh,
                   asked_at > now() - interval '5 minutes' AS retry_diagnostics, repository_id IS NULL AS legacy,
                   head_commit=? AND (repository_id IS NULL OR (repository_id=? AND pr_number=?)) AS matches_head
              FROM work_check_rerun WHERE work_item_id=? AND (head_commit=? OR attempt_id=?)
             ORDER BY attempt_id, try FOR SHARE
            """;

    private static ResultSet read(PreparedStatement ps, WorkItemEvent item) throws SQLException {
        ps.setLong(1, PAUSE.toSeconds());
        ps.setString(2, item.progress().execution().head());
        ps.setObject(3, item.repositoryId());
        ps.setLong(4, item.progress().execution().pullRequest().number());
        ps.setString(5, item.workItemId());
        ps.setString(6, item.progress().execution().head());
        ps.setObject(7, item.progress().attemptId());
        return ps.executeQuery();
    }

    Tries of(Connection c, WorkItemEvent item, List<EventEnvelope> history) throws SQLException {
        List<Claim> claims = new ArrayList<>();
        int next = 1;
        try (PreparedStatement ps = c.prepareStatement(CLAIMS); ResultSet rows = read(ps, item)) {
            while (rows.next()) {
                UUID attempt = rows.getObject("attempt_id", UUID.class);
                int number = rows.getInt("try");
                if (attempt.equals(item.progress().attemptId())) next = Math.max(next, number + 1);
                if (!rows.getBoolean("matches_head")) continue;
                if (rows.getBoolean("legacy")) {
                    if (history == null) history = store.history(c, item.workItemId());
                    if (!WorkCheckRerunHistory.counts(history, attempt, item)) continue;
                }
                claims.add(new Claim(attempt, number, rows.getString("state"), rows.getBoolean("fresh"),
                        rows.getBoolean("retry_diagnostics"), List.of((String[]) rows.getArray("run_ids").getArray())));
            }
        }
        return new Tries(List.copyOf(claims), next, AutomaticRestartSettings.restartsSkipped(c));
    }

    /**
     * What to run again now. Throws when the forge does not answer, so nothing is decided on that. With the restart of
     * skipped reviews off nothing runs again: green checks would start no review.
     */
    Possible next(WorkItemEvent item, List<FailedCheck> red, Tries tries) {
        if (tries.refused(item.progress().attemptId())) return Possible.not(State.REFUSED);
        if (!tries.claims().isEmpty() || !tries.restarts()) return Possible.not(State.IMPOSSIBLE);
        WorkLandTarget target = targets.of(item);
        return target == null ? Possible.not(State.IMPOSSIBLE)
                : target.lander().checkReruns().possible(target.repo(), item.progress().execution().head(), red);
    }

    private static List<String> ids(List<Run> runs) {
        return runs.stream().map(Run::id).distinct().toList();
    }

    Settlement settlement(WorkItemEvent item, List<FailedCheck> failed, Tries tries) {
        List<String> ids = tries.claims().stream().filter(row -> !"refused".equals(row.state()))
                .flatMap(row -> row.runIds().stream()).distinct().toList();
        boolean noneStarted = tries.claims().stream().allMatch(row -> "refused".equals(row.state()));
        if (ids.isEmpty() && (failed.isEmpty() || noneStarted)) return Settlement.SETTLED;
        WorkLandTarget target = targets.of(item);
        return target == null ? Settlement.REFUSED
                : target.lander().checkReruns().settlement(target.repo(), new Observation(item.progress().execution().head(), ids, failed));
    }

    record Request(Tries seen, List<Run> runs) {}

    /** The try after {@code seen}, in the caller's transaction under the item lock, where {@code seen} was compared again. */
    boolean claim(Connection c, WorkItemEvent item, Request request) throws SQLException {
        Tries seen = request.seen();
        if (!seen.claims().isEmpty() || !seen.restarts()) return false;
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO work_check_rerun(attempt_id,try,work_item_id,head_commit,repository_id,pr_number,state,run_ids)"
                + " VALUES (?,?,?,?,?,?,'asked',?) ON CONFLICT DO NOTHING")) {
            ps.setObject(1, item.progress().attemptId());
            ps.setInt(2, seen.nextNumber());
            ps.setString(3, item.workItemId());
            ps.setString(4, item.progress().execution().head());
            ps.setObject(5, item.repositoryId());
            ps.setLong(6, item.progress().execution().pullRequest().number());
            ps.setArray(7, c.createArrayOf("text", ids(request.runs()).toArray()));
            return ps.executeUpdate() == 1;
        }
    }

    /** Sends the claimed try {@code number}, after its transaction. A lost answer leaves it as asked: it counts, and the next look decides. */
    void start(WorkItemEvent item, List<Run> runs, int number) {
        WorkLandTarget target = targets.of(item);
        Answer answer = target == null ? Answer.REFUSED : target.lander().checkReruns().start(target.repo(), runs);
        LOG.infof("work item %s: automatic rerun of failed jobs in %d CI run(s) on %s (%s)",
                item.workItemId(), runs.size(), item.progress().execution().head(), answer);
        record(item.progress().attemptId(), number, answer);
    }

    void record(UUID attempt, int number, Answer answer) {
        if (answer == Answer.FAILED) return;
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "UPDATE work_check_rerun SET state=? WHERE attempt_id=? AND try=? AND state='asked'")) {
            ps.setString(1, answer.name().toLowerCase(Locale.ROOT));
            ps.setObject(2, attempt);
            ps.setInt(3, number);
            ps.executeUpdate();
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }
}
