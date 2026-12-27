package dev.codespire.runworker;

import dev.codespire.contract.command.HarnessSignInCommand;
import dev.codespire.contract.event.HarnessSignInResult;
import dev.codespire.harness.HarnessAdapter;
import dev.codespire.runtime.EnterpriseEnvironment;
import dev.codespire.runtime.SignInRuntime;
import dev.codespire.runtime.SignInStartFailed;
import dev.codespire.runtime.SignInStep;
import dev.codespire.runtime.SignInUnitSpec;
import dev.codespire.secrets.SecretScrub;
import org.jboss.logging.Logger;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * One sign-in, from its Start to the destroyed unit, on its own thread (never on the thread that holds the record).
 *
 * <p>Everything this session reports it reports as the unit's owner: steps arrive only after the runtime created the
 * unit for this start, and a start that meets another owner's unit says nothing.
 */
final class SignInSession {

    /** The code, then the credential, then the report that the broker did not take it. Each waits for the broker. */
    private static final int REPORTS = 3;

    private static final Logger LOG = Logger.getLogger(SignInSession.class);

    /**
     * How long to wait for the CLI to print the link and the code. Short, because this is a local process starting
     * up rather than a person deciding.
     */
    static final Duration PROMPT_TIMEOUT = Duration.ofSeconds(60);

    static final String STOPPED_DETAIL = "the run worker stopped during the sign-in; start it again";

    private static final long MEGABYTE = 1024L * 1024L;

    /** The sign-in container's limits. The chart's files/unit-sizes.yaml repeats them (ChartAgentLimitsTest). */
    static final long MEMORY_BYTES = 512 * MEGABYTE;

    static final long NANO_CPUS = 1_000_000_000L;

    /** Keys a sign-in's entry in LiveSecrets apart from any run id. */
    private static final String SIGN_IN_SECRETS = "sign-in:";

    private final SignInParts parts;

    private final HarnessSignInCommand.Start command;

    private final String signInId;

    SignInSession(SignInParts parts, HarnessSignInCommand.Start command) {
        this.parts = parts;
        this.command = command;
        this.signInId = command.signInId();
    }

    /** The most that one may take. Its start and the wait for its code are inside the person's time. */
    static Duration longest(SignInRuntime runtime, Duration brokerWait) {
        return HarnessSignInCommand.MAX_WAIT.plus(runtime.endWindow()).plus(brokerWait.multipliedBy(REPORTS));
    }

    void run() {
        // One unit per sign-in id, claimed before anything is created. A redelivered Start loses here.
        if (!parts.units().claim(signInId)) {
            LOG.infof("sign-in %s is already running here; ignoring a repeated start", signInId);
            return;
        }
        try {
            admit().ifPresent(this::startAndFollow);
        } finally {
            // The only release, after the unit is destroyed: a second one earlier let a duplicate Start claim the id
            // while the unit was being removed, and this one then wiped that claim.
            parts.units().release(signInId);
        }
    }

    /**
     * The checks before any unit exists. A Start that could not show its code before its window closes opens nothing
     * and SAYS nothing: with two workers, a late copy reaching one of them would otherwise fail a sign-in the other
     * runs. Ending a sign-in nobody runs is the orchestrator's job (HarnessSignIns.resendUnclaimed).
     */
    private Optional<HarnessAdapter.SignInFlow> admit() {
        if (!command.mayOpenAt(Instant.now(parts.clock()), PROMPT_TIMEOUT)) {
            LOG.infof("not starting sign-in %s: requested at %s, and its start window has closed",
                    signInId, command.requestedAt());
            return Optional.empty();
        }
        if (parts.units().takeCancel(signInId)) {
            report(new HarnessSignInResult.Failed(signInId, HarnessSignInResult.Failed.CANCELLED,
                    "the sign-in was cancelled before it started"));
            return Optional.empty();
        }
        Optional<HarnessAdapter.SignInFlow> flow = parts.harnesses().forName(command.harness()).signIn();
        if (flow.isEmpty()) {
            report(new HarnessSignInResult.Failed(signInId, HarnessSignInResult.Failed.UNIT_FAILED,
                    "this harness has no subscription sign-in"));
        }
        return flow;
    }

    private void startAndFollow(HarnessAdapter.SignInFlow flow) {
        SignInPrompt prompt = new SignInPrompt(flow.verificationHost());
        start(spec(flow), prompt).ifPresent(handle -> follow(handle, prompt, flow.resultPath()));
    }

    private SignInUnitSpec spec(HarnessAdapter.SignInFlow flow) {
        Instant now = Instant.now(parts.clock());
        // The start may take only until the code must be on screen: a code shown later is discarded.
        Duration startWithin = Duration.between(now, command.promptDeadline());
        return new SignInUnitSpec(signInId, command.image(), flow.command(), flow.resultPath(),
                EnterpriseEnvironment.NONE, MEMORY_BYTES, NANO_CPUS, 64 * MEGABYTE,
                command.remainingWait(now), startWithin);
    }

    private Optional<SignInRuntime.Handle> start(SignInUnitSpec spec, SignInPrompt prompt) {
        try {
            SignInRuntime.Handle handle = parts.runtime().start(spec, prompt::accept, this::reached);
            parts.units().own(signInId, handle);
            if (parts.units().isStopping()) {
                // The shutdown began while the unit was being created, so its pass did not see it; owned now.
                parts.results().await(signInId, stopOwned(parts, signInId, handle));
                return Optional.empty();
            }
            return Optional.of(handle);
        } catch (SignInRuntime.AlreadyClaimed taken) {
            // Another start holds the unit. Its state cannot tell a live owner from a dead one, so the unit is left
            // to its owner, the Cancel and the age-fenced sweep, and nothing is said (PR #168).
            LOG.infof("sign-in %s is already held on this daemon (running=%s); leaving it to its owner",
                    signInId, taken.existingIsRunning());
        } catch (SignInStartFailed owned) {
            // The unit was this start's own, so its failure is a fact about this sign-in (§6a).
            FieldedLog.warn(LOG, "sign-in: the unit this worker created failed to start",
                    SignInStartFailure.fields(signInId, owned));
            report(new HarnessSignInResult.Failed(signInId, owned.reason(), OwnedStartFailure.sentence(owned.reason())));
        } catch (RuntimeException failed) {
            // Before this worker owns a unit, a failure says nothing about the sign-in: another worker may hold it.
            // So it is logged and dropped; the orchestrator re-sends the start (review of PR #168).
            FieldedLog.warn(LOG, "sign-in: no unit could be started here; leaving it to a retry",
                    SignInStartFailure.fields(signInId, failed));
        }
        return Optional.empty();
    }

    private void follow(SignInRuntime.Handle handle, SignInPrompt prompt, String resultPath) {
        if (parts.units().takeCancel(signInId)) {
            // It arrived while the unit was being created, the window the claim alone cannot cover.
            parts.runtime().cancel(handle);
        }
        try {
            if (showCode(prompt)) awaitApproval(handle, resultPath);
        } finally {
            LiveSecrets.forget(SIGN_IN_SECRETS + signInId);
            // ALWAYS, including after a failure: what this removes is a credential the operator just created.
            if (!parts.runtime().destroy(handle)) {
                LOG.errorf("sign-in %s: its unit could not be confirmed destroyed", signInId);
            }
        }
    }

    /** @return true once the code is on the operator's screen. */
    private boolean showCode(SignInPrompt prompt) {
        Instant promptBy = command.promptDeadline();
        if (!awaitPrompt(prompt, promptBy)) {
            // Never invent a link or a code, and never pick between two: an operator sent to a guessed address
            // will type their account credentials into whatever is there.
            report(new HarnessSignInResult.Failed(signInId, HarnessSignInResult.Failed.UNIT_FAILED,
                    prompt.ambiguous()
                            ? "the sign-in tool printed more than one address or code, so none was used"
                            : "the sign-in tool printed no link and code this build could read"));
            return false;
        }
        if (Instant.now(parts.clock()).isAfter(promptBy)) {
            // Printed too late: the orchestrator has ended, or is about to end, this row as not started.
            LOG.infof("sign-in %s printed its code after its window closed; discarding the unit", signInId);
            return false;
        }
        // ONE reading of the clock for the expiry, the sooner of the vendor's and the person's (review of PR #168).
        Instant shown = Instant.now(parts.clock());
        Instant approveBy = command.approvalDeadline();
        Instant expires = prompt.expiresIn().map(shown::plus).filter(vendor -> vendor.isBefore(approveBy))
                .orElse(approveBy);
        report(new HarnessSignInResult.Prompted(signInId, prompt.link(), prompt.code(), expires));
        progress(HarnessSignInResult.Progress.WAITING_FOR_APPROVAL);
        return true;
    }

    private void awaitApproval(SignInRuntime.Handle handle, String resultPath) {
        Duration left = Duration.between(Instant.now(parts.clock()), command.approvalDeadline());
        SignInRuntime.Exit exit = parts.runtime().awaitExit(handle, left.isNegative() ? Duration.ZERO : left);
        if (!(exit instanceof SignInRuntime.Exit.Observed observed)) {
            parts.runtime().cancel(handle);
            boolean fault = exit instanceof SignInRuntime.Exit.Unobservable;
            report(new HarnessSignInResult.Failed(signInId,
                    fault ? HarnessSignInResult.Failed.UNIT_FAILED : HarnessSignInResult.Failed.EXPIRED,
                    fault ? "the sign-in could not be watched to the end" : "nobody approved the code before it expired"));
            return;
        }
        progress(HarnessSignInResult.Progress.COLLECTING);
        HarnessSignInResult collected = collect(handle, observed.code(), resultPath);
        if (!report(collected) && collected instanceof HarnessSignInResult.Completed) {
            // The credential reached nobody, and the unit holding the only other copy is destroyed next. A second
            // send travels the same failed path and is not claimed to arrive (UNVERIFIED.md A5).
            LOG.errorf("sign-in %s completed but could not be delivered; the credential is discarded", signInId);
            report(new HarnessSignInResult.Failed(signInId, HarnessSignInResult.Failed.UNIT_FAILED,
                    "the sign-in finished but could not be delivered; start it again"));
        }
    }

    /**
     * Reads what the unit wrote and seals it for the orchestrator. Never parsed beyond the fields that were measured.
     */
    private HarnessSignInResult collect(SignInRuntime.Handle handle, int exit, String resultPath) {
        Optional<byte[]> written = parts.runtime().result(handle, resultPath);
        if (exit != 0 || written.isEmpty()) {
            return new HarnessSignInResult.Failed(signInId, HarnessSignInResult.Failed.UNIT_FAILED,
                    "the sign-in ended without a credential (exit " + exit + ")");
        }
        String body = new String(written.get(), StandardCharsets.UTF_8);
        // A person's account credential, in this process until the unit is destroyed; see LiveSecrets.
        LiveSecrets.register(SIGN_IN_SECRETS + signInId, () -> SecretScrub.of(Credentials.signInSecrets(body).stream()
                .map(secret -> new SecretScrub.Credential(null, secret)).toList()));
        String mode = SignInAuthMode.of(body);
        if (mode == null) {
            return new HarnessSignInResult.Failed(signInId, HarnessSignInResult.Failed.UNIT_FAILED,
                    "the sign-in file did not say which mode it is");
        }
        return new HarnessSignInResult.Completed(signInId,
                parts.encryption().encryptString(body, HarnessSignInResult.sealedAad(signInId)), mode,
                SignInAuthMode.identity(body));
    }

    /** Waits for the code, but never past the window it must be on screen by. */
    private boolean awaitPrompt(SignInPrompt prompt, Instant promptBy) {
        Instant patience = Instant.now(parts.clock()).plus(PROMPT_TIMEOUT);
        Instant deadline = patience.isBefore(promptBy) ? patience : promptBy;
        while (Instant.now(parts.clock()).isBefore(deadline)) {
            if (prompt.ambiguous()) return false;
            if (prompt.complete()) return true;
            try {
                Thread.sleep(100);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return prompt.complete();
    }

    /**
     * Stops and removes an owned unit for a worker that is shutting down, and says {@code worker_stopped}, once per
     * sign-in. Removed, not only stopped: a stopped Docker container keeps what it wrote, which after an approval is
     * the seat's credential (§2g). No wait for the unit to be gone, or for the broker: the caller waits for the
     * report. A failed cancel or removal is logged and the caller goes on.
     */
    static CompletableFuture<?> stopOwned(SignInParts parts, String signInId, SignInRuntime.Handle handle) {
        if (!parts.units().markStopped(signInId)) return CompletableFuture.completedFuture(null);
        try {
            parts.runtime().cancel(handle);
        } catch (RuntimeException failure) {
            LOG.errorf(failure, "sign-in %s: its unit could not be cancelled on shutdown", signInId);
        }
        try {
            parts.runtime().removeNow(handle);
        } catch (RuntimeException failure) {
            LOG.errorf(failure, "sign-in %s: its unit could not be removed on shutdown; the sweep removes it",
                    signInId);
        }
        return parts.results().send(new HarnessSignInResult.Failed(signInId,
                HarnessSignInResult.Failed.WORKER_STOPPED, STOPPED_DETAIL));
    }

    /** A step the runtime saw, reported by its wire name. Called only after the runtime created this start's unit. */
    private void reached(SignInStep step) {
        progress(step.name());
    }

    private void progress(String step) {
        parts.units().reached(signInId, step);
        if (parts.units().isStopped(signInId)) return;
        parts.results().post(new HarnessSignInResult.Progress(signInId, step, Instant.now(parts.clock())));
    }

    /** Sends a result unless the shutdown already answered for this sign-in with {@code worker_stopped}. */
    private boolean report(HarnessSignInResult result) {
        if (parts.units().isStopped(signInId)) {
            LOG.infof("sign-in %s: not reported, the worker stopped it", signInId);
            return false;
        }
        return parts.results().deliver(result);
    }
}
