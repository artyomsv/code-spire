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
import dev.codespire.orchestrator.imageregistry.SealedImageRegistries;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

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
    private static final Logger LOG = Logger.getLogger(WorkVerifyDispatcher.class);

    @Inject WorkDispatch sends;
    @Inject DataSource dataSource;
    @Inject WorkItemStore store;
    @Inject WorkVerifyTransport transport;
    @Inject WorkVerifyResults results;
    @Inject FactorySlots slots;
    @Inject SealedBuildStores stores;
    @Inject SealedImageRegistries registries;

    /**
     * @param target the worker it goes to, as the claim wrote it down; null when it goes to none
     * @param answer why it goes to none: the reason of its result, which is known here. Null when it is sent
     */
    private record Claimed(RunCommand.VerifyWork command, RunTarget target, UUID token, String answer) {
        static Claimed answered(RunCommand.VerifyWork command, String reason) {
            return new Claimed(command, null, null, reason);
        }
    }

    /** @return whether the check holds a slot now: it was sent, or nobody can say that it was not
     *  @throws NoFreeSlot when the check may go and no slot is free for it
     *  @throws NoRoomOnItsHost when the free slots are on workers that cannot read its build or cannot make its images */
    public boolean dispatch(FactoryTurn turn) {
        UUID attempt = turn.attemptId();
        KnownPartitions known = turn.topic().get();
        Claimed claimed = QuarkusTransaction.requiringNew().call(() -> claim(turn, known));
        if (claimed == null) return false;
        if (claimed.answer() != null) {
            answer(claimed.command(), claimed.answer());
            return false;
        }
        var binding = claimed.command().work();
        var send = new WorkDispatch.Coordinates(WorkDispatch.Kind.VERIFY, binding.workItemId(), binding.generation(), attempt, claimed.token());
        if (!sends.authorize(send)) return false;
        RunLaunch.Outcome outcome;
        try { outcome = transport.dispatch(claimed.command(), claimed.target()); }
        catch (RuntimeException unknown) { outcome = new RunLaunch.Uncertain(new IllegalStateException("Verify dispatch outcome is unknown", unknown)); }
        if (outcome instanceof RunLaunch.DefiniteMiss) {
            sends.missed(send);
            return false;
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
        return true;
    }

    /**
     * Ends a check that no run worker can answer better: a stale one is refused, and one with no commands, or with tools that
     * no worker can make, is answered. Never sends. The early pass has no snapshot yet.
     */
    void settle(UUID attempt, FactorySlots.Usage snapshot) {
        Claimed known = QuarkusTransaction.requiringNew().call(() -> {
            RunCommand.VerifyWork command = stillWaiting(attempt);
            if (command == null) return null;
            try (Connection c = dataSource.getConnection()) {
                return Claimed.answered(command, answerWithoutAWorker(c, requestFor(c, command), snapshot));
            } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        });
        if (known != null && known.answer() != null) answer(known.command(), known.answer());
    }

    private record Request(RunCommand.VerifyWork command, SlotNeeds needs) {}

    /** From the command and not from the row: the command is what the worker gets. */
    private static Request requestFor(Connection c, RunCommand.VerifyWork command) throws SQLException {
        return new Request(command, new SlotNeeds(WorkStarts.hostsOf(c, command.runId()), command.hasTools()));
    }

    /** @return the reason of the result, or null when a run worker must find it */
    private String answerWithoutAWorker(Connection c, Request request, FactorySlots.Usage snapshot) throws SQLException {
        RunCommand.VerifyWork command = request.command();
        SlotNeeds needs = request.needs();
        if (command.commands().isEmpty()) return WorkVerification.NO_CHECKS;
        if (!needs.images()) return null;
        // Waiting can be reconsidered next pass. A refusal ends the attempt, so confirm it with a fresh count.
        if (snapshot != null && !snapshot.lacksAMaker(needs)) return null;
        if (!slots.usage(c).lacksAMaker(needs)) return null;
        LOG.warnf("verify %s for %s has checks with tools, and no run worker at work that can read its build can make their images",
                command.attemptId(), command.runId());
        return WorkVerification.IMAGE_UNAVAILABLE;
    }

    /**
     * The answer is known here, so no run worker is asked. The row is still pending until the result is stored, so a crash
     * in between only repeats this, and another orchestrator can claim it in between: then that send stays.
     */
    private void answer(RunCommand.VerifyWork command, String reason) {
        results.applyUnsent(new RunVerification.RunWorkVerified(command.runId(), command.work(), new WorkVerification(command.attemptId(),
                command.head(), WorkVerification.Outcome.UNVERIFIED, reason, List.of())));
    }

    /** @return the check, claimed when a run worker gets it; null when there is nothing to do */
    private Claimed claim(FactoryTurn turn, KnownPartitions known) {
        RunCommand.VerifyWork command = stillWaiting(turn.attemptId());
        if (command == null) return null;
        try (Connection c = dataSource.getConnection()) {
            Request request = requestFor(c, command);
            String answer = answerWithoutAWorker(c, request, null);
            if (answer != null) return Claimed.answered(command, answer);
            RunTarget target = slots.requireFree(c, turn.needing(request.needs()), known);
            RunCommand.VerifyWork sent = withLogins(c, command.endingAt(markClaimed(c, command, target)));
            // Last: the row and the run worker count with the real limit, and only an older worker reads the other one.
            return new Claimed(sent.forImageMakers(), target, WorkDispatch.stage(c, WorkDispatch.Kind.VERIFY, command.attemptId()), null);
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    /** Both are encrypted for this run. A check without tools needs no image registry, so it does not get the login. */
    private RunCommand.VerifyWork withLogins(Connection c, RunCommand.VerifyWork command) throws SQLException {
        RunCommand.VerifyWork stored = command.withStore(stores.holding(c, command.runId(), command.runId()).orElse(null));
        return command.hasTools() ? stored.withRegistry(registries.selected(c, command.runId()).orElse(null)) : stored;
    }

    /** @return when nobody waits for the check any more, as it is stored: {@link WorkVerifyDeadline} and the run worker both use it */
    private static Instant markClaimed(Connection c, RunCommand.VerifyWork command, RunTarget target) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE work_verify_effect SET state='uncertain',reason='dispatch_claimed',sent_at=now(),"
                + "sent_limit_seconds=?,expires_at=now()+make_interval(secs => ?),dispatched_to=?,dispatched_partition=? WHERE attempt_id=? RETURNING expires_at")) {
            ps.setLong(1, command.limitSeconds());
            ps.setDouble(2, VerifyWait.of(command.limitSeconds()).toSeconds());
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
                item.preparation().verifyCommands(), Math.min(timeout, remainingSeconds(item))).withImages(item.preparation().checkImages());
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
