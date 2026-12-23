package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunVerification;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunRuntime;
import dev.codespire.runtime.RuntimeCallFailedException;
import dev.codespire.runtime.UnitRefusedException;
import dev.codespire.runtime.VerifyRun;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.jboss.logging.Logger;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;

/**
 * Checks a held build with the operator's commands (M4, spec §3). Runs on the build lane, so a verify takes one of
 * the worker's build slots ({@link BuildSlots}) like a build. The claim commits before the ack and before any
 * container; the result is stored before it is sent; a restart reports a verify it lost as could-not-run.
 */
@ApplicationScoped
public class WorkVerifyWorker {
    private static final Logger LOG = Logger.getLogger(WorkVerifyWorker.class);
    /** SIGKILL and SIGTERM. A list, because a check with no exit code asks it for null. */
    private static final List<Integer> KILL_CODES = Arrays.asList(137, 143);
    /** For the watchdog to end its stop of this same build; it is a few calls to the runtime. */
    private static final Duration LONGEST_STOP = Duration.ofMinutes(1);
    private static final VerifyRun COULD_NOT_RUN = new VerifyRun(null, VerifyRun.Prepare.FAILED, List.of(), false);
    private static final VerifyRun NO_ROOM = new VerifyRun(null, VerifyRun.Prepare.NO_ROOM, List.of(), false);
    private static final VerifyRun NOT_RUN = new VerifyRun(null, VerifyRun.Prepare.PREPARED, List.of(), false);
    private static final VerifyRun CHECKPOINT_MISSING = new VerifyRun(null, VerifyRun.Prepare.CHECKPOINT_MISSING, List.of(), false);

    @Inject BuildLane buildLane;
    @Inject WorkVerifyStore store;
    @Inject WorkRunStore runs;
    @Inject HeldUnitSuccessors successors;
    @Inject HeldBuildUsers users;
    @Inject RunClaimStore claims;
    @Inject RunRuntime runtime;
    @Inject RunVerificationReporter reporter;
    @Inject RunRegistry registry;
    Duration longestStop = LONGEST_STOP;
    private final ActiveWork<UUID> active = new ActiveWork<>();

    public CompletionStage<Void> execute(Message<RunCommand> message, RunCommand.VerifyWork command) {
        if (registry.isStopping()) {
            // Neither claimed nor acked, so the broker gives the record to the next worker.
            LOG.infof("verify %s for %s: the worker is stopping; this check is left for the next one",
                    command.attemptId(), command.runId());
            return CompletableFuture.completedFuture(null);
        }
        // Marked active BEFORE the claim commits, so the recovery sweep can never see this row 'running' with
        // no owner and report a live verify as could-not-run.
        active.enter(command.attemptId());
        boolean isLeft = false;
        try {
            isLeft = !delivered(message, command);
        } finally {
            if (!isLeft) active.leave(command.attemptId());
        }
        if (!isLeft) flush();
        return CompletableFuture.completedFuture(null);
    }

    /** @return as {@link #checked} */
    private boolean delivered(Message<RunCommand> message, RunCommand.VerifyWork command) {
        HeldClaim claim = store.claim(command); // The claim commits before the ack: a redelivery runs nothing.
        message.ack().toCompletableFuture().join();
        if (claim.isClaimed()) return checked(command, claim.checks());
        // A refused check is stored finished with its result, so all that is left is to send it.
        LOG.infof("verify %s for %s was not started (%s)", command.attemptId(), command.runId(), claim.answer());
        return true;
    }

    /** @return false when the worker stops: the check is left as it is, and this process's recovery passes it by */
    private boolean checked(RunCommand.VerifyWork command, List<UUID> older) {
        try {
            // Around the removal too: an interrupted one leaves the check to the next worker, whatever it answered.
            finish(command, WorkerStopped.after(() -> registry.isAbandoned(command.runId()), () -> observe(command, older)));
            return true;
        } catch (WorkerStopped | RuntimeException ended) {
            if (!registry.isAbandoned(command.runId())) throw ended;
            LOG.infof("verify %s for %s: the worker stops; the next worker reports this check", command.attemptId(),
                    command.runId());
            return false;
        }
    }

    /** @param clean whether nothing of the attempt is left in the runtime */
    private record Observed(VerifyRun run, boolean clean) {
        /** Ended before anything was made. */
        static Observed untouched(VerifyRun run) {
            return new Observed(run, true);
        }
    }

    /** A held build that waits on this worker's daemon. */
    private record Kept(RunHandle unit, RunCommand.ExecuteWorkRun build) {}

    private void finish(RunCommand.VerifyWork command, Observed observed) {
        store.finish(new RunVerification.RunWorkVerified(command.runId(), command.work(),
                VerifyOutcomes.classify(command, observed.run())));
        if (observed.clean()) users.cleaned(command.attemptId());
    }

    private Observed observe(RunCommand.VerifyWork command, List<UUID> older) {
        if (command.commands().isEmpty()) return Observed.untouched(NOT_RUN);
        if (!(runtime instanceof PublicationRuntime publication)) return Observed.untouched(COULD_NOT_RUN);
        Optional<WorkRunStore.Held> held = runs.find(command.runId()).filter(row -> row.execution().work().equals(command.work()));
        if (held.isEmpty()) return Observed.untouched(CHECKPOINT_MISSING);
        RunCommand.ExecuteWorkRun build = held.orElseThrow().execution();
        if (isStopped(build)) return Observed.untouched(COULD_NOT_RUN);
        Optional<RunHandle> unit = localUnit(command.runId());
        if (unit.isEmpty()) return Observed.untouched(CHECKPOINT_MISSING);
        BooleanSupplier isAbandoned = () -> registry.isAbandoned(command.runId());
        if (!WorkerStopped.after(isAbandoned, () -> users.end(command.runId(), older, HeldBuildUsers.LIMIT))) {
            return Observed.untouched(COULD_NOT_RUN);
        }
        // Asked again: the wait can be minutes, and an arm prepares, with a credential, before it asks for itself.
        if (isStopped(build)) return Observed.untouched(COULD_NOT_RUN);
        WorkerStopped.check(isAbandoned);
        return check(publication, new Kept(unit.orElseThrow(), build), command);
    }

    /** A hold or a cancel: the build can no longer be published, so its check may not touch a credential. */
    private boolean isStopped(RunCommand.ExecuteWorkRun build) {
        return runs.revoked(build) || claims.taken(build.runId(), RunDispatcher.CANCEL_SLOT);
    }

    private Observed check(PublicationRuntime publication, Kept kept, RunCommand.VerifyWork command) {
        // The held build is executing again while it is checked: the orphan watchdog stops a held build nobody
        // executes, and that stop reaches the verify container too (review of PR #184, H-1).
        RunRegistry.LiveRun user = new RunRegistry.LiveRun(kept.unit(), kept.build().execution().harness(), RunNotes.IGNORING, false);
        if (!registry.registerKept(command.runId(), user, longestStop)) {
            LOG.warnf("verify %s for %s did not start: the watchdog's stop of this build did not end in time",
                    command.attemptId(), command.runId());
            return Observed.untouched(COULD_NOT_RUN);
        }
        VerifyRun run;
        boolean clean = false;
        try {
            run = verified(publication, kept, command);
        } finally {
            // Before the row leaves 'running': the next user of this build waits for that, then registers the same id.
            // Not when the worker stops: the check may still run, and the next worker removes it.
            if (!registry.isAbandoned(command.runId())) {
                registry.forget(command.runId());
                clean = removeQuietly(publication, kept.unit(), command.attemptId());
            }
        }
        return new Observed(run, clean);
    }

    private VerifyRun verified(PublicationRuntime publication, Kept kept, RunCommand.VerifyWork command) {
        if (isStopped(kept.build())) return COULD_NOT_RUN; // Asked once more: the registration may have waited.
        try {
            VerifyRun run = WorkerStopped.after(() -> registry.isAbandoned(command.runId()),
                    () -> publication.verifyHeld(kept.unit(), new PublicationKey(command.work().publicationKey()),
                            successors.verifyUnit(kept.build(), command), () -> !isStopped(kept.build())));
            return isKilled(run, kept, command) ? COULD_NOT_RUN : run;
        } catch (UnitRefusedException refused) {
            // The gate shows only "could not run". A refusal's detail is a short name the code chose, never a value.
            LOG.warnf("verify %s for %s was refused: %s", command.attemptId(), command.runId(), refused.detail());
        } catch (RuntimeException failure) {
            // Class only: a message can quote the unit's decrypted environment.
            LOG.warnf("verify %s for %s could not run (%s)", command.attemptId(), command.runId(), failure.getClass().getSimpleName());
            if (failure instanceof RuntimeCallFailedException call && call.isQuotaFull()) return NO_ROOM;
        }
        return COULD_NOT_RUN;
    }

    /**
     * Whether a check ended by a kill, which is no failure of the code. After a removal began, only a code of a kill
     * says so: a check that failed by itself keeps its failure. A check that ran out of memory then has the same code,
     * and nothing tells the two apart. A stopped build is never published, so any failure of its check is the stop's.
     */
    private boolean isKilled(VerifyRun run, Kept kept, RunCommand.VerifyWork command) {
        boolean isAllPassed = run.checks().stream().allMatch(check -> Integer.valueOf(0).equals(check.exitCode()));
        if (isAllPassed) return false;
        boolean isKillCode = run.checks().stream().anyMatch(check -> KILL_CODES.contains(check.exitCode()));
        return isKillCode && users.hasBegunToRemove(command.attemptId()) || isStopped(kept.build());
    }

    @Scheduled(every = "${spire.run.work-recovery:5s}", concurrentExecution = Scheduled.ConcurrentExecution.SKIP,
            skipExecutionIf = Scheduled.ApplicationNotRunning.class)
    public void recover() {
        // The rows name no owner: a worker that takes no verify would end the ones another worker is running.
        if (!buildLane.isOn()) return;
        for (RunCommand.VerifyWork stranded : store.running()) {
            if (active.contains(stranded.attemptId())) continue;
            // A verify this process did not finish proves nothing about the code: never inferred passed.
            finish(stranded, new Observed(stranded.commands().isEmpty() ? NOT_RUN : COULD_NOT_RUN, removeStranded(stranded)));
        }
        flush();
    }

    public void flush() {
        for (RunVerification.RunWorkVerified result : store.unsent()) {
            if (!reporter.report(result)) return;
            store.sent(result.verification().attemptId());
        }
    }

    private Optional<RunHandle> localUnit(String runId) {
        return runtime.discoverUnits().stream().filter(handle -> handle.runId().equals(runId)).findFirst();
    }

    /** @return false when a removal is still owed: it failed, or this worker cannot see the held build */
    private boolean removeStranded(RunCommand.VerifyWork stranded) {
        if (!(runtime instanceof PublicationRuntime publication)) return false;
        return localUnit(stranded.runId()).map(unit -> removeQuietly(publication, unit, stranded.attemptId())).orElse(false);
    }

    /** @return whether nothing of the attempt is left */
    private static boolean removeQuietly(PublicationRuntime publication, RunHandle unit, UUID attempt) {
        try {
            publication.removeVerify(unit, attempt);
            return true;
        } catch (RuntimeException leftover) {
            LOG.warnf("verify %s resources were not removed (%s); the next user of the build removes them",
                    attempt, leftover.getClass().getSimpleName());
            return false;
        }
    }
}
