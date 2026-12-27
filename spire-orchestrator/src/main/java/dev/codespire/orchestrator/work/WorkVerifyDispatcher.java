package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunVerification;
import dev.codespire.contract.work.VerifyWait;
import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkVerification;
import dev.codespire.orchestrator.factory.BuildDefaults;
import dev.codespire.orchestrator.buildstore.SealedBuildStores;
import dev.codespire.orchestrator.factory.RunLaunch;
import dev.codespire.orchestrator.factory.RunTarget;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Sends the verify for a started verify attempt (M4) when {@link FactoryQueue} says so. The claim commits before the command goes on the bus,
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
    @Inject FactorySlots slots;
    @Inject SealedBuildStores stores;

<<<<<<< HEAD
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
=======
    /** @param target the worker it goes to, as the claim wrote it down; null when it has no command to run */
    private record Claimed(RunCommand.VerifyWork command, RunTarget target) {}
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e

<<<<<<< HEAD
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
=======
    /** @return whether the check holds a slot now: it was sent, or nobody can say that it was not
     *  @throws NoFreeSlot when the check may go and no slot is free for it
     *  @throws NoRoomOnItsHost when the free slots are on hosts that cannot read its build */
    public boolean dispatch(FactoryTurn turn) {
        UUID attempt = turn.attemptId();
        KnownPartitions known = turn.topic().get();
        Claimed claimed = QuarkusTransaction.requiringNew().call(() -> claim(turn, known));
        if (claimed == null) return false;
        if (claimed.command().commands().isEmpty()) {
            answerWithoutCommands(claimed.command());
            return false;
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
        }
        var binding = command.work();
        var send = new WorkDispatch.Coordinates(WorkDispatch.Kind.VERIFY, binding.workItemId(), binding.generation(), attempt, token);
        if (!sends.authorize(send)) return;
        RunLaunch.Outcome outcome;
        try { outcome = transport.dispatch(claimed.command(), claimed.target()); }
        catch (RuntimeException unknown) { outcome = new RunLaunch.Uncertain(new IllegalStateException("Verify dispatch outcome is unknown", unknown)); }
        if (outcome instanceof RunLaunch.DefiniteMiss) {
            sends.missed(send);
            return;
        }
        String state = outcome instanceof RunLaunch.Dispatched ? "sent" : "uncertain";
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("UPDATE work_verify_effect SET state=?,reason=? WHERE attempt_id=? AND state='uncertain' AND expires_at=?")) {
            ps.setString(1, state);
            ps.setString(2, "uncertain".equals(state) ? "dispatch_uncertain" : null);
            ps.setObject(3, attempt);
            // Only its own send. A run worker may have given it back meanwhile, and another orchestrator sent it again.
            ps.setTimestamp(4, Timestamp.from(claimed.command().expiresAt()));
            ps.executeUpdate();
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        return !"pending".equals(state);
    }

    /** Ends a check that needs no run worker: a stale one is refused, one with no commands is answered. Never sends. */
    void settle(UUID attempt) {
        RunCommand.VerifyWork command = QuarkusTransaction.requiringNew().call(() -> stillWaiting(attempt));
        if (command != null && command.commands().isEmpty()) answerWithoutCommands(command);
    }

    /**
     * Nothing to run: the answer is known here, so no run worker is asked. The row is still pending until the result is
     * stored, so a crash in between only repeats this.
     */
    private void answerWithoutCommands(RunCommand.VerifyWork command) {
        results.apply(new RunVerification.RunWorkVerified(command.runId(), command.work(), new WorkVerification(command.attemptId(),
                command.head(), WorkVerification.Outcome.UNVERIFIED, WorkVerification.NO_CHECKS, List.of())));
    }

    /** @return the check, claimed when it has commands to run; null when there is nothing to do */
    private Claimed claim(FactoryTurn turn, KnownPartitions known) {
        RunCommand.VerifyWork command = stillWaiting(turn.attemptId());
        if (command == null) return null;
        if (command.commands().isEmpty()) return new Claimed(command, null);
        try (Connection c = dataSource.getConnection()) {
            RunTarget target = slots.requireFree(c, turn.at(WorkStarts.hostsOf(c, command.runId())), known);
            return new Claimed(command.endingAt(markClaimed(c, command, target))
                    .withStore(stores.holding(c, command.runId(), command.runId()).orElse(null)), target);
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

<<<<<<< HEAD
    private RunCommand.VerifyWork claim(UUID attempt, UUID token) {
=======
    /** @return when nobody waits for the check any more, as it is stored: {@link WorkVerifyDeadline} and the run worker both use it */
    private static Instant markClaimed(Connection c, RunCommand.VerifyWork command, RunTarget target) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE work_verify_effect SET state='uncertain',reason='dispatch_claimed',sent_at=now(),"
                + "sent_limit_seconds=?,expires_at=now()+make_interval(secs => ?),dispatched_to=?,dispatched_partition=? WHERE attempt_id=? RETURNING expires_at")) {
            ps.setLong(1, command.timeoutSeconds());
            ps.setDouble(2, VerifyWait.of(command.timeoutSeconds()).toSeconds());
            ps.setString(3, target.workerId());
            ps.setObject(4, target.partition(), java.sql.Types.INTEGER);
            ps.setObject(5, command.attemptId());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new IllegalStateException("The check " + command.attemptId() + " has no row");
                return rs.getTimestamp(1).toInstant();
            }
        }
    }

    /** Locks the item and the row to the end of the transaction. @return the check if it still waits; a stale one is refused */
    private RunCommand.VerifyWork stillWaiting(UUID attempt) {
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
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
<<<<<<< HEAD
            if (item.preparation().verifyCommands().isEmpty()) return commandFor(item, attempt);
            try (PreparedStatement ps = c.prepareStatement("UPDATE work_verify_effect SET state='uncertain',reason='awaiting_send',send_claim=? WHERE attempt_id=?")) {
                ps.setObject(1, token); ps.setObject(2, attempt);
                ps.executeUpdate();
            }
=======
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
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
