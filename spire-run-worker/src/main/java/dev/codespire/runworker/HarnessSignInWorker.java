package dev.codespire.runworker;

import dev.codespire.contract.command.HarnessSignInCommand;
import dev.codespire.contract.event.HarnessSignInResult;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.runtime.SignInRuntime;
import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.scheduler.Scheduled;
import io.smallrye.reactive.messaging.annotations.Blocking;
import io.smallrye.reactive.messaging.kafka.Record;
import io.smallrye.reactive.messaging.kafka.api.IncomingKafkaRecordMetadata;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.interceptor.Interceptor;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.reactive.messaging.Channel;
import org.eclipse.microprofile.reactive.messaging.Emitter;
import org.eclipse.microprofile.reactive.messaging.Incoming;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.jboss.logging.Logger;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.Semaphore;

/**
 * Runs one trusted sign-in unit per command, and reports what the operator must do (M3.5 part F).
 *
 * <p>The handler acks on receipt and hands the command to a thread of its own. A sign-in waits on a person for up to
 * fourteen minutes; held on the handler, its record aged past the channel's threshold, the channel failed and the
 * worker was restarted (live, 2026-12-01). Starts run behind a small bound; cancels never wait behind them.
 */
@ApplicationScoped
public class HarnessSignInWorker {

    private static final Logger LOG = Logger.getLogger(HarnessSignInWorker.class);

    /** Sign-ins that may start at once here. One subscription harness allows one open sign-in today (V78). */
    static final int START_PERMITS = 4;

    /**
     * How old a sign-in unit must be before the sweep treats it as abandoned: past the longest a sign-in may run (the
     * orchestrator's ceiling is fourteen minutes, the vendor's code lasts fifteen).
     */
    private static final Duration ABANDONED_AFTER = Duration.ofMinutes(30);

    /** The time the deadlines are read against. Replaceable so a test can make a unit start slowly. */
    Clock clock = Clock.systemUTC();

    /** Where sign-ins and cancels run. Replaceable so a test can run them on its own thread. */
    Executor threads = task -> Thread.ofVirtual().name("sign-in").start(task);

    @Inject SignInRuntime runtime;
    @Inject EncryptionService encryption;
    @Inject HarnessRegistry harnesses;
    @Inject WorkInHand hand;
    @Inject StopDeadline deadline;

    /** Keyed and AWAITABLE: a Record send answers a stage, which a bare Message send does not. */
    @Inject @Channel("harness-sign-in-results-out")
    Emitter<Record<String, HarnessSignInResult>> results;

    /** How long to wait for the broker before calling a result undelivered. */
    @ConfigProperty(name = "spire.run.result-ack-seconds")
    long ackSeconds;

    /** The sign-ins this process claims and owns, and the step each one reached. */
    final SignInUnits units = new SignInUnits();

    /** What the stop said and the broker has not answered yet, by sign-in. */
    private final Map<String, CompletableFuture<?>> stopReports = new LinkedHashMap<>();

    private final Semaphore startPermits = new Semaphore(START_PERMITS);

    /**
     * Acks and hands the command on. No emit and no runtime call here, not even on a failure: an emit waits on the
     * broker and a runtime call on the cluster, and either holds the record this thread is answering for (§2c).
     * Only a Start that a drain refuses is not acked: the broker gives it to the next worker.
     */
    @Incoming("harness-sign-in-commands-in")
    @Blocking(ordered = false)
    public CompletionStage<Void> onCommand(Message<HarnessSignInCommand> message) {
        HarnessSignInCommand command = message.getPayload();
        if (command == null) {
            // The deserializer answers null for a record it could not read. Nacked, so the channel's dead-letter
            // queue keeps it: an ack would throw away a Start or a Cancel and leave nothing to find.
            LOG.warnf("a harness sign-in command could not be read (%s); sent to the dead-letter queue",
                    origin(message));
            return message.nack(new IllegalArgumentException("an unreadable harness sign-in command"));
        }
        try {
            switch (command) {
                case HarnessSignInCommand.Start start -> {
                    if (!submitStart(start)) return CompletableFuture.completedFuture(null);
                }
                case HarnessSignInCommand.Cancel cancel -> threads.execute(reporting(cancel.signInId(), () -> cancel(cancel)));
            }
        } catch (RuntimeException failure) {
            LOG.errorf(failure, "harness sign-in %s could not be handed to a thread", command.signInId());
        }
        return message.ack();
    }

    /**
     * A Start refused here says nothing: the orchestrator re-sends an unclaimed Start every 30 s.
     *
     * @return false when the next worker is to have it, because this one drains
     */
    private boolean submitStart(HarnessSignInCommand.Start start) {
        if (units.isStopping()) {
            LOG.infof("sign-in %s not started: this worker is stopping", start.signInId());
            return true;
        }
        if (!startPermits.tryAcquire()) {
            LOG.warnf("sign-in %s not started: %d sign-ins are already starting here", start.signInId(), START_PERMITS);
            return true;
        }
        String name = inHandAs(start.signInId());
        if (!hand.enter(name)) {
            startPermits.release();
            LOG.infof("sign-in %s: this worker drains; the command is left for the next one", start.signInId());
            return false;
        }
        try {
            SignInSession session = new SignInSession(parts(), start);
            Runnable signIn = reporting(start.signInId(), () -> runHoldingPermit(session));
            threads.execute(() -> runInHand(name, signIn));
        } catch (RuntimeException rejected) {
            startPermits.release();
            hand.leave(name);
            throw rejected;
        }
        return true;
    }

    /** What {@link WorkInHand} calls a sign-in. */
    static String inHandAs(String signInId) {
        return "sign-in " + signInId;
    }

    /** Left last, after a failure was reported too. */
    private void runInHand(String name, Runnable signIn) {
        try {
            signIn.run();
        } finally {
            hand.leave(name);
        }
    }

    private void runHoldingPermit(SignInSession session) {
        try {
            session.run();
        } finally {
            startPermits.release();
        }
    }

    /**
     * A failure nothing else caught ends the sign-in by its class name, as the handler used to. Not while stopping:
     * the shutdown has answered {@code worker_stopped}, and a second terminal result could arrive after it.
     */
    private Runnable reporting(String signInId, Runnable work) {
        return () -> {
            try {
                work.run();
            } catch (RuntimeException failure) {
                LOG.errorf(failure, "harness sign-in %s could not be handled", signInId);
                if (units.isStopping()) return;
                signInResults().deliver(new HarnessSignInResult.Failed(signInId,
                        HarnessSignInResult.Failed.UNIT_FAILED, failure.getClass().getSimpleName()));
            }
        };
    }

    /**
     * Stops a sign-in, wherever its unit is: owned here, still being created here, another process's (found by
     * {@code find}, which is not age-fenced as {@code discover} is), or not created yet, in which case the intent is
     * remembered and the Start refuses to create one.
     */
    private void cancel(HarnessSignInCommand.Cancel command) {
        String signInId = command.signInId();
        Optional<SignInRuntime.Handle> owned = units.owned(signInId);
        if (owned.isPresent()) {
            runtime.cancel(owned.get());
        } else if (units.holds(signInId)) {
            cancelWhileStarting(signInId);
        } else {
            cancelForeign(signInId);
        }
        signInResults().deliver(new HarnessSignInResult.Failed(signInId, HarnessSignInResult.Failed.CANCELLED,
                command.reason()));
    }

    /** This process's start is still creating the unit: once it has a handle it cancels and destroys it. */
    private void cancelWhileStarting(String signInId) {
        units.rememberCancel(signInId, Instant.now(clock));
        runtime.find(signInId).ifPresent(runtime::cancel);
    }

    /**
     * Not this process's unit, so its owner may be gone. On Docker a cancel only stops the container and the removal
     * was the owner's (§3g), so it is destroyed here. A cancelled sign-in is never collected, so nothing is lost.
     */
    private void cancelForeign(String signInId) {
        Optional<SignInRuntime.Handle> found = runtime.find(signInId);
        if (found.isEmpty()) {
            units.rememberCancel(signInId, Instant.now(clock));
            return;
        }
        runtime.cancel(found.get());
        if (!runtime.destroy(found.get())) {
            LOG.errorf("sign-in %s: its unit could not be confirmed destroyed", signInId);
        }
    }

    /**
     * On SIGTERM (a deploy, a drain, a liveness kill): take no more Starts, cancel every owned unit and say so at once,
     * instead of after the heartbeat window. A start still creating its unit stops it once it owns it.
     */
    void stop(@Observes @Priority(Interceptor.Priority.APPLICATION + 400) ShutdownEvent event) {
        deadline.begin();
        units.stopAll();
        SignInParts parts = parts();
        units.ownedUnits().forEach((id, unit) -> stopReports.put(id, SignInSession.stopOwned(parts, id, unit)));
    }

    /** After {@link ReadOnlyRunShutdown}, so that a broker that is away does not keep the reviews' units running. */
    void awaitStopReports(@Observes @Priority(Interceptor.Priority.APPLICATION + 600) ShutdownEvent event) {
        stopReports.forEach((id, sent) -> signInResults().await(id, sent, deadline.timeLeft()));
    }

    /**
     * Repeats the current step of every sign-in this process holds, so the orchestrator can tell a live owner from a
     * lost one (§3). On its own thread, never in a sign-in's task: a sign-in blocked on the runtime or on a send would
     * otherwise stop its own heartbeat. A sign-in with no step yet, one that ended, or one the shutdown answered for
     * says nothing; neither does a stopping worker.
     */
    @Scheduled(every = "${spire.harness-sign-in.heartbeat-interval:20s}",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP,
            skipExecutionIf = Scheduled.ApplicationNotRunning.class)
    void heartbeat() {
        if (units.isStopping()) return;
        SignInResults sender = signInResults();
        Instant now = Instant.now(clock);
        units.currentSteps().forEach((signInId, step) -> {
            if (!units.isStopped(signInId)) sender.post(new HarnessSignInResult.Progress(signInId, step, now));
        });
    }

    /**
     * Destroys sign-in units nobody is coming back for: what survives a process that died is a container holding
     * somebody's account credential. Bounded by AGE, not by this process's map, because a second instance's live
     * unit is not in it either. Delayed past startup, when the emitter is not yet usable.
     */
    @Scheduled(every = "${spire.harness-sign-in.sweep-interval:5m}",
            delayed = "${spire.harness-sign-in.sweep-delay:2m}",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void destroyAbandonedUnits() {
        for (SignInRuntime.Handle handle : runtime.discover(ABANDONED_AFTER)) {
            if (units.holds(handle.unitId())) continue;
            if (runtime.destroy(handle)) {
                LOG.infof("destroyed an abandoned sign-in unit for %s", handle.unitId());
                signInResults().deliver(new HarnessSignInResult.Failed(handle.unitId(),
                        HarnessSignInResult.Failed.UNIT_FAILED,
                        "this sign-in was abandoned and has been cleaned up; start it again"));
            }
        }
        units.forgetCancelsBefore(Instant.now(clock).minus(ABANDONED_AFTER));
    }

    /** Where a record came from, never what it holds. */
    static String origin(Message<?> message) {
        return message.getMetadata(IncomingKafkaRecordMetadata.class)
                .map(record -> record.getTopic() + "/" + record.getPartition() + "@" + record.getOffset())
                .orElse("no record metadata");
    }

    private SignInParts parts() {
        return new SignInParts(runtime, harnesses, encryption, clock, units, signInResults());
    }

    private SignInResults signInResults() {
        return new SignInResults(results, ackSeconds);
    }
}
