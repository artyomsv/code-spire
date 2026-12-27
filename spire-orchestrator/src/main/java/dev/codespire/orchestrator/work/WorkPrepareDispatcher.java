package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkDraftBinding;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.contract.work.WorkItemStop;
import dev.codespire.contract.work.WorkPreparation;
import dev.codespire.orchestrator.factory.BuildDefaults;
import dev.codespire.orchestrator.factory.FactoryRunProjection;
import dev.codespire.orchestrator.factory.RunLaunch;
import dev.codespire.orchestrator.factory.RunTarget;
import dev.codespire.orchestrator.factory.WorkDraftAssembly;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;

/**
 * Dispatches a pending specification or plan run of a generated item (M4 slice 3, A4) when {@link FactoryQueue} says so,
 * the pattern of {@link WorkRunDispatcher}:
 * the claim commits {@code pending → uncertain} before the broker send, a definite miss re-arms the row, and an
 * uncertain send is never repeated. Only M2's explicit dispatch resolution, which records a proven never-ran run as
 * DISPATCH_FAILED, re-arms an uncertain row. The ticket and the base head are read before the claim, outside any lock;
 * the claim re-checks the item, the authority, the policy the attempt was admitted under and the setup under the lock.
 *
 * <p>A plan run reads the approved specification from this deployment's own rows and clones the commit the specification
 * run read, so a ticket edited after the approval changes nothing it is given (Review Focus 7).
 */
@ApplicationScoped
public class WorkPrepareDispatcher {
    private static final Set<String> STARTS = Set.of("PHASE_STARTED", "DRAFT_RETRY_REQUESTED");
    /** The first wait after a remote read did not answer; each later one doubles. */
    private static final long FIRST_BACKOFF_SECONDS = 30;
    /** The reads in a row that may fail before the item stops with the read's own reason, about 7.5 minutes in. */
    private static final int MAX_DEFERRALS = 5;

    @Inject DataSource dataSource;
    @Inject WorkDispatch sends;
    @Inject WorkItemStore store;
    @Inject WorkItemTransitions transitions;
    @Inject WorkDraftAssembly assembly;
    @Inject FactoryRunProjection runs;
    @Inject WorkPrepareTransport transport;
    @Inject WorkPrepareReads reads;
    @Inject BuildDefaults defaults;
    @Inject WorkItemArtifacts artifacts;
    @Inject FactorySlots slots;

<<<<<<< HEAD
    /** What a claim works from: the effect row, the authority observed, and the remote reads. */
    private record Claim(WorkPrepareReads.Effect effect, WorkItemTransitions.Observation observed, WorkPrepareReads.Reads remote, UUID token) {}
=======
    /** What a claim works from: its turn, the effect row, the authority observed, the remote reads, and the partitions asked for last. */
    private record Claim(FactoryTurn turn, WorkPrepareReads.Effect effect, WorkItemTransitions.Observation observed, WorkPrepareReads.Reads remote,
                         KnownPartitions known) {}
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e

<<<<<<< HEAD
    @Scheduled(every = "${spire.work-prepare-interval:5s}", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    public void drain() {
        sends.recoverResolved(WorkDispatch.Kind.DRAFT);
        List<UUID> pending = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT attempt_id FROM work_prepare_effect WHERE state='pending'"
                     + " AND (retry_after IS NULL OR retry_after<=now()) ORDER BY created_at LIMIT 20");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) pending.add(rs.getObject(1, UUID.class));
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        for (UUID attempt : pending) dispatch(attempt);
    }
=======
    /** A claimed run and the worker it goes to, as the claim wrote it down. */
    private record Claimed(RunCommand.ExecuteWorkDraftRun command, RunTarget target) {}
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e

    /** @return whether the run holds a slot now: it was sent, or nobody can say that it was not
     *  @throws NoFreeSlot when the run may go and no slot is free for it */
    public boolean dispatch(FactoryTurn turn) {
        UUID attempt = turn.attemptId();
        WorkPrepareReads.Effect effect = reads.effect(attempt);
        if (effect == null) return false;
        WorkItemEvent read = store.load(effect.itemId());
        if (WorkItemStop.byOperator(read)) return;
        WorkItemTransitions.Observation observed = transitions.observe(read.sourceId(), read.issue());
        WorkPrepareReads.Reads remote = reads.read(read, observed);
<<<<<<< HEAD
        UUID token = UUID.randomUUID();
        WorkDraftAssembly.Prepared prepared = QuarkusTransaction.requiringNew().call(() -> claim(new Claim(effect, observed, remote, token)));
        if (prepared == null) return;
        var binding = prepared.command().draft();
        var send = new WorkDispatch.Coordinates(WorkDispatch.Kind.DRAFT, binding.workItemId(), binding.generation(), attempt, token);
        if (!sends.authorize(send)) return;
=======
        Claim claim = new Claim(turn, effect, observed, remote, turn.topic().get());
        Claimed claimed = QuarkusTransaction.requiringNew().call(() -> claim(claim));
        if (claimed == null) return false;
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
        RunLaunch.Outcome outcome;
        try { outcome = transport.dispatch(claimed.command(), claimed.target()); }
        catch (RuntimeException unknown) { outcome = new RunLaunch.Uncertain(new IllegalStateException("Draft dispatch outcome is unknown", unknown)); }
        if (outcome instanceof RunLaunch.DefiniteMiss) {
            sends.missed(send);
            return;
        }
        String state = outcome instanceof RunLaunch.Dispatched ? "sent" : "uncertain";
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("UPDATE work_prepare_effect SET state=?,reason=?,updated_at=now() WHERE attempt_id=? AND state='uncertain'")) {
            ps.setString(1, state);
            ps.setString(2, "uncertain".equals(state) ? "dispatch_uncertain" : null);
            ps.setObject(3, attempt);
            ps.executeUpdate();
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        return !"pending".equals(state);
    }

    private Claimed claim(Claim claim) {
        UUID attempt = claim.effect().attempt();
        try (Connection c = dataSource.getConnection()) {
            if (!transitions.current(c, claim.observed())) return null;
            WorkItemTransitions.lockItem(c, claim.effect().itemId());
            List<EventEnvelope> history = store.history(claim.effect().itemId());
            WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
            if (!claimable(c, claim.effect(), item)) return null;
            if (claim.remote().deferral() != null) { defer(c, claim, history); return null; }
            String refusal = refusal(claim, history, item);
            if (refusal != null) { stop(c, history, new Stop(attempt, refusal)); return null; }
            // The setup changed after it was read: the next pass reads it again, with the head of its base branch.
            if (defaults.get(c, item.repositoryId(), false).revision() != claim.remote().setup().revision()) return null;
            if (setupChangedSinceSpecification(claim, item)) { stop(c, history, new Stop(attempt, "draft_setup_changed")); return null; }
            // After the refusals and the deferral, so that those need no free slot.
            RunTarget target = slots.requireFree(c, claim.turn(), claim.known());
            WorkDraftAssembly.Prepared prepared = claimed(c, claim, item);
            if (prepared == null) return null;
            sentTo(c, prepared.command().runId(), target);
            return new Claimed(prepared.command(), target);
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        catch (java.io.IOException failure) { throw new IllegalStateException("Cannot persist the draft dispatch", failure); }
    }

    /** In the claim's transaction: the next claim counts the run for the worker that reads this partition. */
    private static void sentTo(Connection c, String runId, RunTarget target) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE factory_run SET dispatched_to=?,dispatched_partition=? WHERE run_id=?")) {
            ps.setString(1, target.workerId()); ps.setObject(2, target.partition(), java.sql.Types.INTEGER); ps.setString(3, runId);
            ps.executeUpdate();
        }
    }

    /** The row is still pending and the item still runs this attempt; a stale row is refused, never dispatched. */
    private boolean claimable(Connection c, WorkPrepareReads.Effect effect, WorkItemEvent item) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT state,generation FROM work_prepare_effect WHERE attempt_id=? FOR UPDATE")) {
            ps.setObject(1, effect.attempt());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || !"pending".equals(rs.getString(1))) return false;
                String phase = effect.kind() == WorkDraftBinding.Kind.SPEC ? "spec" : "plan";
                if (rs.getLong(2) != item.generation() || !effect.attempt().equals(item.progress().attemptId())
                        || !"active".equals(item.workflowStatus()) || !phase.equals(item.phase()) || item.draft() == null) {
                    refuse(c, effect.attempt(), "work_item_changed");
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Why this run may not be bought: a read that failed, or a policy that changed since the decision which admitted
     * this attempt (not the newer observational projection intake may have written meanwhile). Null when it may.
     */
    private String refusal(Claim claim, List<EventEnvelope> history, WorkItemEvent item) {
        if (claim.remote().refusal() != null) return claim.remote().refusal();
        UUID attempt = claim.effect().attempt();
        WorkItemEvent admitted = WorkItemTransitions.facts(history).stream()
                .filter(event -> STARTS.contains(event.milestone()) && attempt.equals(event.progress().attemptId()))
                .findFirst().orElseThrow(() -> new IllegalStateException("Draft attempt " + attempt + " has no admission decision"));
        WorkItemTransitions.Observation observed = claim.observed();
        if (!transitions.select(observed, item).equals(admitted.policy()) || observed.policy().revision() != admitted.policyRevision())
            return "policy_changed_before_dispatch";
        return null;
    }

    /**
     * A plan run clones the commit its specification read, so it is bought only under the setup that specification was
     * dispatched with: another base branch, harness or model would make the plan for coordinates that commit does not
     * belong to, and registration would then accept the mix under the plan's own revision (decision 15).
     */
    private static boolean setupChangedSinceSpecification(Claim claim, WorkItemEvent item) {
        return claim.effect().kind() == WorkDraftBinding.Kind.PLAN && claim.remote().setup().revision() != item.draft().setupRevision();
    }

    private WorkDraftAssembly.Prepared claimed(Connection c, Claim claim, WorkItemEvent item) throws SQLException, java.io.IOException {
        WorkPrepareReads.Effect effect = claim.effect();
        WorkPrepareReads.Reads remote = claim.remote();
        WorkDraftBinding binding = new WorkDraftBinding(item.workItemId(), item.generation(), effect.attempt(), effect.kind(),
                WorkPrepareReads.provisionalDigest(remote.setup().revision(), remote.ticket(), effect.kind()));
        boolean plan = effect.kind() == WorkDraftBinding.Kind.PLAN;
        String prompt = plan ? planPrompt(c, item, claim)
                : new WorkDraftPrompts(PromptPaths.forItem(item)).specification(remote.ticket(), effect.retryError(), effect.note());
        // The plan is made against the commit its specification read, which is also the base the preparation registers.
        String base = plan ? item.draft().baseCommit() : remote.head();
        WorkDraftAssembly.Prepared prepared;
        try { prepared = assembly.assemble(c, new WorkDraftAssembly.Request(claim.observed().source(), item, remote.setup(), prompt, base, binding)); }
        catch (IllegalStateException | jakarta.ws.rs.BadRequestException unavailable) {
            stop(c, store.history(item.workItemId()), new Stop(effect.attempt(), WorkRunAssemblyRefusals.reasonOf(unavailable)));
            return null;
        }
        String runId = prepared.command().runId();
        if (!runs.queued(prepared.row(), (plan ? "Plan" : "Specification") + " for work item " + item.issue().issueKey(), item.repositoryId())) {
            refuse(c, effect.attempt(), "run_already_recorded");
            return null;
        }
        associate(c, runId, binding);
        markClaimed(c, new ClaimedRun(runId, binding, remote.setup().revision(), claim.token()));
        return prepared;
    }

    /** The queued run, the binding it was dispatched under and the setup revision it was bought with. */
    private record ClaimedRun(String runId, WorkDraftBinding binding, long setupRevision, UUID token) {}

    /** Ties the queued run to the item and its draft attempt; a run already tied to another is refused. */
    private static void associate(Connection c, String runId, WorkDraftBinding binding) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE factory_run SET work_item_id=?,work_phase_attempt_id=? WHERE run_id=?"
                + " AND (work_item_id IS NULL OR (work_item_id=? AND work_phase_attempt_id=?))")) {
            ps.setString(1, binding.workItemId()); ps.setObject(2, binding.attemptId()); ps.setString(3, runId);
            ps.setString(4, binding.workItemId()); ps.setObject(5, binding.attemptId());
            if (ps.executeUpdate() != 1) throw new IllegalStateException("Run association already exists");
        }
    }

    /** Marks the effect claimed before the dispatch: an outcome lost after this is uncertain, never resent. */
    private static void markClaimed(Connection c, ClaimedRun run) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE work_prepare_effect SET state='uncertain',reason='awaiting_send',run_id=?,"
                + "provisional_digest=?,setup_revision=?,send_claim=?,updated_at=now() WHERE attempt_id=?")) {
            ps.setString(1, run.runId()); ps.setString(2, run.binding().provisionalDigest()); ps.setLong(3, run.setupRevision());
            ps.setObject(4, run.token()); ps.setObject(5, run.binding().attemptId());
            ps.executeUpdate();
        }
    }

    /** The approved specification as stored, its digest, the setup's checks and the most steps the item can build now (§6.4). */
    private String planPrompt(Connection c, WorkItemEvent item, Claim claim) throws SQLException {
        WorkPreparation.Artifact approved = item.draft().specification();
        String specification = artifacts.read(c, item.workItemId(), approved.storedId())
                .orElseThrow(() -> new IllegalStateException("Work item " + item.workItemId() + " names a specification it does not store"));
        WorkDraftPrompts.PlanInput input = new WorkDraftPrompts.PlanInput(specification, approved.sha256(),
                claim.remote().setup().verifyCommands(), item.progress().planStepBound(item.policy().limits()));
        return new WorkDraftPrompts(PromptPaths.forItem(item)).plan(input, claim.effect().retryError(), claim.effect().note());
    }

    /**
     * A remote read did not answer: the row stays pending with the read's reason and a doubling backoff, and nothing is
     * decided. Only {@value #MAX_DEFERRALS} failures in a row stop the item, so a forge that never answers still ends it
     * by name instead of leaving it active forever. A rate limit waits for its reset and is not one of those failures;
     * it has its own bound, {@value WorkRateWait#MAX_WAITS} waits in a row.
     */
    private void defer(Connection c, Claim claim, List<EventEnvelope> history) throws SQLException, java.io.IOException {
        UUID attempt = claim.effect().attempt();
        String reason = claim.remote().deferral().reason();
        if (claim.remote().deferral().retryAt() != null) {
            if (!waitForReset(c, attempt, claim.remote().deferral())) stop(c, history, new Stop(attempt, WorkRateWait.PERSISTED));
            return;
        }
        int deferrals;
        try (PreparedStatement ps = c.prepareStatement("UPDATE work_prepare_effect SET reason=?,deferrals=deferrals+1,waits=0,"
                + "retry_after=now()+?::bigint*POWER(2,deferrals)*interval '1 second',updated_at=now()"
                + " WHERE attempt_id=? AND state='pending' RETURNING deferrals")) {
            ps.setString(1, reason); ps.setLong(2, FIRST_BACKOFF_SECONDS); ps.setObject(3, attempt);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return;
                deferrals = rs.getInt(1);
            }
        }
        if (deferrals >= MAX_DEFERRALS) stop(c, history, new Stop(attempt, reason));
    }

    /** False when the waits in a row are used up. The caller holds the pending row's lock. */
    private static boolean waitForReset(Connection c, UUID attempt, WorkPrepareReads.Deferral deferral) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE work_prepare_effect SET reason=?,waits=waits+1,retry_after=?,updated_at=now()"
                + " WHERE attempt_id=? AND state='pending' AND waits<?")) {
            ps.setString(1, deferral.reason());
            ps.setTimestamp(2, java.sql.Timestamp.from(WorkRateWait.bounded(deferral.retryAt(), java.time.Instant.now())));
            ps.setObject(3, attempt); ps.setInt(4, WorkRateWait.MAX_WAITS);
            return ps.executeUpdate() == 1;
        }
    }

    /** Which draft attempt cannot be bought, and the rule's reason. */
    private record Stop(UUID attempt, String reason) {}

    /**
     * The run cannot be bought: the row is refused and the item stops with the rule's own reason, as a build's does. The
     * item is the last fact of the history the stop is decided under, so the two cannot drift apart.
     */
    private void stop(Connection c, List<EventEnvelope> history, Stop stop) throws SQLException, java.io.IOException {
        refuse(c, stop.attempt(), stop.reason());
        WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
        WorkItemEvent stopped = WorkItemLifecycle.state(item, "stopped", stop.reason(), "WORK_ITEM_REFUSED", item.gate(), item.progress().reserve(false));
        transitions.decide(c, new WorkItemTransitions.Decision(history, stopped, "draft-refused:" + stop.attempt()));
    }

    private void refuse(Connection c, UUID attempt, String reason) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE work_prepare_effect SET state='refused',reason=?,updated_at=now() WHERE attempt_id=? AND state='pending'")) {
            ps.setString(1, reason); ps.setObject(2, attempt);
            ps.executeUpdate();
        }
    }
}
