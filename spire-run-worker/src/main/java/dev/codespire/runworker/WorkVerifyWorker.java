package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunVerification;
import dev.codespire.contract.work.VerifyWait;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunRuntime;
import dev.codespire.runtime.RuntimeCallFailedException;
import dev.codespire.runtime.UnitRefusedException;
import dev.codespire.runtime.VerifyRun;
import dev.codespire.secrets.WithoutText;
import io.quarkus.scheduler.Scheduled;
import io.smallrye.reactive.messaging.kafka.api.IncomingKafkaRecordMetadata;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.jboss.logging.Logger;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * Checks a held build with the operator's commands (M4, spec §3). Runs on the build lane, so a verify takes one of
 * the worker's build slots ({@link BuildSlots}) like a build. The claim commits before the ack and before any
 * container; the result is stored before it is sent; a check whose worker is gone is reported as could-not-run, by a
 * worker that took it over.
 */
@ApplicationScoped
public class WorkVerifyWorker {
    private static final Logger LOG = Logger.getLogger(WorkVerifyWorker.class);
    /** SIGKILL and SIGTERM. A list, because a check with no exit code asks it for null. */
    private static final List<Integer> KILL_CODES = Arrays.asList(137, 143);
    /** Keys the secrets of one check apart from those of its build, under the same run id. */
    static final String CHECK_SECRETS = ":check:";
    static final VerifyRun COULD_NOT_RUN = new VerifyRun(null, VerifyRun.Prepare.FAILED, List.of(), false);
    private static final VerifyRun NO_ROOM = new VerifyRun(null, VerifyRun.Prepare.NO_ROOM, List.of(), false);
    private static final VerifyRun NOT_RUN = new VerifyRun(null, VerifyRun.Prepare.PREPARED, List.of(), false);
    private static final VerifyRun CHECKPOINT_MISSING = new VerifyRun(null, VerifyRun.Prepare.CHECKPOINT_MISSING, List.of(), false);

    @Inject BuildLane buildLane;
    @Inject WorkVerifyStore store;
    @Inject WorkRunStore runs;
    @Inject HeldUnitSuccessors successors;
    @Inject CheckImages images;
    @Inject HeldBuildUsers users;
    @Inject RunClaimStore claims;
    @Inject RunRuntime runtime;
    @Inject RunVerificationReporter reporter;
    @Inject RunRegistry registry;
    @Inject StoredBuilds stored;
    @Inject RunFailures failures;
    @Inject WorkInHand hand;
    LongSupplier nanoTime = System::nanoTime;
    private final ActiveWork<UUID> active = new ActiveWork<>();
    private final UnsentChecks answers = new UnsentChecks(this);

    public CompletionStage<Void> execute(Message<RunCommand> message, RunCommand.VerifyWork command) {
        if (registry.isStopping()) {
            // Neither claimed nor acked, so the broker gives the record to the next worker.
            LOG.infof("verify %s for %s: the worker is stopping; this check is left for the next one",
                    command.attemptId(), command.runId());
            return CompletableFuture.completedFuture(null);
        }
        // Marked active BEFORE the claim commits: the row names this worker, and this worker's recovery ends its own
        // running rows that nothing here marks.
        active.enter(command.attemptId());
        boolean isLeft = false;
        try {
            isLeft = !delivered(message, command);
        } finally {
            if (!isLeft) {
                active.leave(command.attemptId());
                answers.keep(command);
            }
        }
        if (!isLeft) flush();
        return CompletableFuture.completedFuture(null);
    }

    /** @return as {@link #checked} */
    private boolean delivered(Message<RunCommand> message, RunCommand.VerifyWork command) {
        if (isGivenUp(message, command)) {
            LOG.warnf("verify %s for %s came too late and is not begun", command.attemptId(), command.runId());
            message.ack().toCompletableFuture().join();
            return true;
        }
        stored.learn(command.runId(), command.store());
        HeldClaim claim = store.claim(command); // The claim commits before the ack: a redelivery runs nothing.
        message.ack().toCompletableFuture().join();
        if (claim.isClaimed()) return checked(command, claim.checks());
        // A refused check is stored finished with its result, so all that is left is to send it.
        LOG.infof("verify %s for %s was not started (%s)", command.attemptId(), command.runId(), claim.answer());
        return true;
    }

    /** The orchestrator reports such a check at the same end, so nothing is said here. An older one sends no end: then the record's time counts. */
    private static boolean isGivenUp(Message<RunCommand> message, RunCommand.VerifyWork command) {
        return Optional.ofNullable(command.expiresAt()).or(() -> message.getMetadata(IncomingKafkaRecordMetadata.class)
                .filter(record -> !command.hasNoLimit()) // It is refused later, with an answer.
                .map(record -> record.getTimestamp().plus(VerifyWait.of(command.limitSeconds()))))
                .map(end -> VerifyWait.isOver(end, Instant.now())).orElse(false);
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
            giveUp(command.attemptId());
            return false;
        }
    }

    /** Lets another worker end the check at once. Without it, that waits until this worker counts as dead. */
    private void giveUp(UUID attempt) {
        boolean isInterrupted = Thread.interrupted(); // The connection pool refuses an interrupted thread.
        try {
            store.giveUp(attempt);
        } catch (RuntimeException unrecorded) {
            LOG.warnf(WithoutText.of(unrecorded), "verify %s was not given up; another worker ends it when this one counts"
                    + " as dead", attempt);
        } finally {
            if (isInterrupted) Thread.currentThread().interrupt();
        }
    }

    /** @param clean whether nothing of the attempt is left in the runtime */
    private record Observed(VerifyRun run, boolean clean) {
        /** Ended before anything was made. */
        static Observed untouched(VerifyRun run) {
            return new Observed(run, true);
        }
    }

    private void finish(RunCommand.VerifyWork command, Observed observed) {
        boolean isRecorded = store.finish(new RunVerification.RunWorkVerified(command.runId(), command.work(),
                VerifyOutcomes.classify(command, observed.run())));
        if (!isRecorded) {
            // Another worker took this one for dead and answers for the check, its removal too.
            LOG.warnf("verify %s for %s is no longer this worker's; its result is dropped", command.attemptId(), command.runId());
            return;
        }
        if (observed.clean()) users.cleaned(command.attemptId());
    }

    private Observed observe(RunCommand.VerifyWork command, List<UUID> older) {
        if (command.commands().isEmpty()) return Observed.untouched(NOT_RUN);
        if (!(runtime instanceof PublicationRuntime publication)) return Observed.untouched(COULD_NOT_RUN);
        Optional<WorkRunStore.Held> held = runs.find(command.runId()).filter(row -> row.execution().work().equals(command.work()));
        if (held.isEmpty()) return Observed.untouched(CHECKPOINT_MISSING);
        RunCommand.ExecuteWorkRun build = held.orElseThrow().execution();
        if (isStopped(build)) return Observed.untouched(COULD_NOT_RUN);
        Optional<RunHandle> unit = new HeldUnits(runtime, stored).usable(command.runId());
        if (unit.isEmpty()) return Observed.untouched(CHECKPOINT_MISSING);
        BooleanSupplier isAbandoned = () -> registry.isAbandoned(command.runId());
        if (!WorkerStopped.after(isAbandoned, () -> users.end(command.runId(), older, HeldBuildUsers.LIMIT))) {
            return Observed.untouched(COULD_NOT_RUN);
        }
        // Asked again: the wait can be minutes, and an arm prepares, with a credential, before it asks for itself.
        if (!mayGoOn(build, command)) return Observed.untouched(COULD_NOT_RUN);
        WorkerStopped.check(isAbandoned);
        return check(new HeldChecks.Kept(publication, unit.orElseThrow(), build), command);
    }

    /** A hold or a cancel: the build can no longer be published, so its check may not touch a credential. */
    private boolean isStopped(RunCommand.ExecuteWorkRun build) {
        return runs.revoked(build) || claims.taken(build.runId(), RunDispatcher.CANCEL_SLOT);
    }

    /** The same, and the check is still this worker's: another one may have taken it over during a long wait. */
    private boolean mayGoOn(RunCommand.ExecuteWorkRun build, RunCommand.VerifyWork command) {
        return !isStopped(build) && store.isMine(command.attemptId());
    }

    private Observed check(HeldChecks.Kept kept, RunCommand.VerifyWork command) {
        // The held build is executing again while it is checked, so this worker's watchdog passes it by, and a stop of the
        // worker reaches the check. A watchdog of another worker reads the check's row (HeldStops).
        registry.register(command.runId(), kept.build().execution().harness(), kept.unit(), RunNotes.IGNORING);
        // Another worker may have built it, and then nothing here holds its credentials for the log filter.
        String secrets = LiveSecrets.ofCheck(command);
        LiveSecrets.register(secrets, () -> failures.scrubFor(kept.build().execution()));
        VerifyRun run;
        boolean clean = false;
        try {
            run = verified(kept, command);
        } finally {
            // Before the row leaves 'running': the next user of this build waits for that, then registers the same id.
            // Not when the worker stops: the check may still run, and the next worker removes it.
            if (!registry.isAbandoned(command.runId())) {
                registry.forget(command.runId());
                clean = removeQuietly(kept.runtime(), kept.unit(), command.attemptId());
            }
            LiveSecrets.forget(secrets);
        }
        return new Observed(run, clean);
    }

    private VerifyRun verified(HeldChecks.Kept kept, RunCommand.VerifyWork command) {
        BooleanSupplier isAbandoned = () -> registry.isAbandoned(command.runId());
        try {
            HeldChecks.Dependencies worker = new HeldChecks.Dependencies(successors, images, nanoTime);
            VerifyRun run = WorkerStopped.after(isAbandoned, () -> new HeldChecks(worker, isAbandoned)
                    .run(kept, command, () -> mayGoOn(kept.build(), command)));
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
    private boolean isKilled(VerifyRun run, HeldChecks.Kept kept, RunCommand.VerifyWork command) {
        boolean isAllPassed = run.checks().stream().allMatch(check -> Integer.valueOf(0).equals(check.exitCode()));
        if (isAllPassed) return false;
        boolean isKillCode = run.checks().stream().anyMatch(check -> KILL_CODES.contains(check.exitCode()));
        return isKillCode && users.hasBegunToRemove(command.attemptId()) || isStopped(kept.build());
    }

    @Scheduled(every = "${spire.run.work-recovery:5s}", concurrentExecution = Scheduled.ConcurrentExecution.SKIP,
            skipExecutionIf = Scheduled.ApplicationNotRunning.class)
    public void recover() {
        for (RunCommand.VerifyWork stranded : endable()) {
            if (active.contains(stranded.attemptId())) continue; // It was claimed after that look.
            if (registry.isStopping()) return;
            if (store.takeOver(stranded.attemptId()) && !endedOrGivenUp(stranded)) return;
        }
        flush();
    }

    /** A worker that takes no check leaves them to those that do, and ends only what none of them ended for long. */
    private List<RunCommand.VerifyWork> endable() {
        return buildLane.isOn() ? store.endable(runtime.type(), active.ids()) : store.leftByAll(runtime.type(), active.ids());
    }

    /** This worker lives, so its heartbeat would keep a row that it cannot end away from every other worker. */
    private boolean endedOrGivenUp(RunCommand.VerifyWork stranded) {
        try {
            return ended(stranded);
        } catch (RuntimeException failure) {
            giveUp(stranded.attemptId());
            throw failure;
        }
    }

    /** @return false when the worker began to stop: what an interrupted removal left is the next worker's */
    private boolean ended(RunCommand.VerifyWork stranded) {
        boolean isRemoved = removeStranded(stranded);
        if (registry.isStopping()) {
            giveUp(stranded.attemptId());
            return false;
        }
        // A verify this process did not finish proves nothing about the code: never inferred passed.
        finish(stranded, new Observed(stranded.commands().isEmpty() ? NOT_RUN : COULD_NOT_RUN, isRemoved));
        return true;
    }

    public void flush() {
        answers.send();
    }

    /** @return false when a removal is still owed: it failed, or this worker cannot see the held build */
    private boolean removeStranded(RunCommand.VerifyWork stranded) {
        if (!(runtime instanceof PublicationRuntime publication)) return false;
        return new HeldUnits(runtime, stored).usable(stranded.runId())
                .map(unit -> removeQuietly(publication, unit, stranded.attemptId())).orElse(false);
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
