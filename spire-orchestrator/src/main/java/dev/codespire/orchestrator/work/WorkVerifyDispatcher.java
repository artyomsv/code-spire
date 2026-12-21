package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunVerification;
import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkVerification;
import dev.codespire.orchestrator.factory.BuildDefaults;
import dev.codespire.orchestrator.factory.RunLaunch;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Sends the verify for a started verify attempt (M4). The claim commits before the command goes on the bus,
 * and an uncertain send is never resent automatically: the worker's own claim makes a duplicate harmless,
 * but nothing here should rely on that to decide what happened.
 */
@ApplicationScoped
public class WorkVerifyDispatcher {
    @Inject DataSource dataSource;
    @Inject WorkDispatch sends;
    @Inject WorkItemStore store;
    @Inject WorkVerifyTransport transport;
    @Inject WorkVerifyResults results;

    @Scheduled(every = "${spire.work-run-interval:5s}", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    public void drain() {
        sends.recoverUnsent(WorkDispatch.Kind.VERIFY);
        List<UUID> pending = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT attempt_id FROM work_verify_effect WHERE state='pending' ORDER BY created_at LIMIT 20");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) pending.add(rs.getObject(1, UUID.class));
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        for (UUID attempt : pending) dispatch(attempt);
    }

    public void dispatch(UUID attempt) {
        UUID token = UUID.randomUUID();
        RunCommand.VerifyWork command = QuarkusTransaction.requiringNew().call(() -> claim(attempt, token));
        if (command == null) return;
        if (command.commands().isEmpty()) {
            // Nothing to run: the answer is known here, so no run worker is asked. The row is still pending until the
            // result is stored, so a crash in between only repeats this.
            results.apply(new RunVerification.RunWorkVerified(command.runId(), command.work(), new WorkVerification(attempt, command.head(),
                    WorkVerification.Outcome.UNVERIFIED, WorkVerification.NO_CHECKS, List.of())));
            return;
        }
        var binding = command.work();
        var send = new WorkDispatch.Coordinates(WorkDispatch.Kind.VERIFY, binding.workItemId(), binding.generation(), attempt, token);
        if (!sends.authorize(send)) return;
        RunLaunch.Outcome outcome;
        try { outcome = transport.dispatch(command); }
        catch (RuntimeException unknown) { outcome = new RunLaunch.Uncertain(new IllegalStateException("Verify dispatch outcome is unknown", unknown)); }
        if (outcome instanceof RunLaunch.DefiniteMiss) {
            sends.missed(send);
            return;
        }
        String state = outcome instanceof RunLaunch.Dispatched ? "sent" : "uncertain";
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("UPDATE work_verify_effect SET state=?,reason=? WHERE attempt_id=? AND state='uncertain'")) {
            ps.setString(1, state);
            ps.setString(2, "uncertain".equals(state) ? "dispatch_uncertain" : null);
            ps.setObject(3, attempt);
            ps.executeUpdate();
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    private RunCommand.VerifyWork claim(UUID attempt, UUID token) {
        try (Connection c = dataSource.getConnection()) {
            String id;
            try (PreparedStatement ps = c.prepareStatement("SELECT work_item_id FROM work_verify_effect WHERE attempt_id=?")) {
                ps.setObject(1, attempt);
                try (ResultSet rs = ps.executeQuery()) { if (!rs.next()) return null; id = rs.getString(1); }
            }
            WorkItemTransitions.lockItem(c, id);
            WorkItemEvent item = (WorkItemEvent) store.history(id).getLast().payload();
            String head;
            long generation;
            try (PreparedStatement ps = c.prepareStatement("SELECT state,generation,head FROM work_verify_effect WHERE attempt_id=? FOR UPDATE")) {
                ps.setObject(1, attempt);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next() || !"pending".equals(rs.getString(1))) return null;
                    generation = rs.getLong(2);
                    head = rs.getString(3);
                }
            }
            if (!isStillVerifying(item, attempt, generation, head)) {
                refuse(c, attempt);
                return null;
            }
            if (item.preparation().verifyCommands().isEmpty()) return commandFor(item, attempt);
            try (PreparedStatement ps = c.prepareStatement("UPDATE work_verify_effect SET state='uncertain',reason='awaiting_send',send_claim=? WHERE attempt_id=?")) {
                ps.setObject(1, token); ps.setObject(2, attempt);
                ps.executeUpdate();
            }
            return commandFor(item, attempt);
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    /** The item is still in this verify attempt, of this generation, at this head, with a preparation to read. */
    private static boolean isStillVerifying(WorkItemEvent item, UUID attempt, long generation, String head) {
        WorkExecution execution = item.progress().execution();
        return generation == item.generation() && attempt.equals(item.progress().attemptId()) && "verify".equals(item.phase())
                && "active".equals(item.workflowStatus()) && execution != null && Objects.equals(head, execution.head())
                && item.preparation() != null;
    }

    private static RunCommand.VerifyWork commandFor(WorkItemEvent item, UUID attempt) {
        WorkExecution execution = item.progress().execution();
        long declared = item.preparation().verifyTimeoutSeconds();
        // A version 4 preparation carries no checks and no limit: it answers no_checks_declared.
        long timeout = declared > 0 ? declared : BuildDefaults.DEFAULT_VERIFY_SECONDS;
        return new RunCommand.VerifyWork(execution.runId(), execution.build(), attempt, execution.head(),
                item.preparation().verifyCommands(), Math.min(timeout, remainingSeconds(item)));
    }

    /**
     * The item's wall time left, as a build is clamped to it (review of PR #184, M-2). Verify starts only while
     * time is left, so this is at least one second; the floor covers a clock read at the exact limit.
     */
    private static long remainingSeconds(WorkItemEvent item) {
        return Math.max(1, item.policy().limits().maxWallClockSeconds() - item.progress().wallSeconds());
    }

    private static void refuse(Connection c, UUID attempt) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE work_verify_effect SET state='refused',reason='work_item_changed' WHERE attempt_id=? AND state='pending'")) {
            ps.setObject(1, attempt);
            ps.executeUpdate();
        }
    }
}
