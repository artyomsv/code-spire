package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunFailureFacts;
import dev.codespire.contract.event.RunResult;
import dev.codespire.harness.ReportedFailure;
import dev.codespire.runtime.UnitNotStartedException;
import dev.codespire.runtime.UnitRefusedException;
import dev.codespire.secrets.SecretScrub;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.util.ArrayList;
import java.util.List;

/**
 * The one place the worker turns a failure into a {@link RunResult.RunFailed}.
 *
 * <p>Two properties have to hold of <em>every</em> failure this service emits, and both were
 * previously enforced per call site, which is another way of saying they were not enforced. The
 * retry answer comes from the cause rather than from whoever is constructing the result, and the
 * detail carries none of the run's credentials.
 *
 * <p>Splitting them across classes is how they drifted. The launcher gained both and the dispatcher
 * kept neither, so its {@code RESULT_UNPUBLISHABLE} said "not retryable" on the wire while the
 * taxonomy answered the opposite for the cause stored beside it, and its catch-all — the one that
 * receives the exception nobody has reviewed, by definition — built its detail from a raw message.
 * A shared collaborator is the only shape in which "every failure goes through one place" is a
 * statement about the worker rather than about one of its classes.
 */
@ApplicationScoped
public class RunFailures {

    private static final Logger LOG = Logger.getLogger(RunFailures.class);

    /**
     * The longest detail worth storing. Agent-influenced text reaches this field through the
     * publisher — a bundle's ref names, a rejected tree path — and {@code failure_detail} is a
     * {@code TEXT} column with no bound of its own.
     */
    private static final int MAX_DETAIL_CHARS = 8192;

    private static final String CLIPPED = "… [detail clipped]";

    @Inject
    Credentials credentials;

    /** Holds the one credential a run does not carry: the proxy password, if the URL has one. */
    @Inject
    EnterpriseEnvironmentConfig enterprise;

    /**
     * A failure whose retry answer is the cause's and whose detail carries no credential.
     *
     * <p>Usage is left UNKNOWN here, and a caller that measured it adds it with
     * {@link RunResult.RunFailed#withUsage(java.util.Map)}. Defaulting it to an empty map would
     * assert the run was free, and a failure is not a free outcome: an agent can work for an hour
     * and then have its push rejected. The payer is the command's, so a failure that is charged names its key.
     */
    public RunResult.RunFailed of(RunCommand.ExecuteRun command, String cause, String detail) {
        return new RunResult.RunFailed(command.runId(), cause,
                clip(scrubFor(command).clean(detail)),
                RunFailureCause.of(cause).isRetryable(), null, List.of()).withPayer(command.payer());
    }

    /**
     * The same failure with what the harness reported and the vendor's request id, each on its own. Every part is cleaned:
     * control characters first, so a credential that one breaks up is whole when it is looked for, then the credentials and
     * the addresses ({@link FailureText}), and the record's own bounds last, so a cut never leaves half of one. An
     * identifier is not vendor prose, so only the run's own credentials are looked for in it.
     */
    RunResult.RunFailed reported(RunCommand.ExecuteRun command, RunResult.RunFailed failed, FailureReport report) {
        if (report.isEmpty()) {
            return failed;
        }
        SecretScrub scrub = scrubFor(command);
        ReportedFailure harness = report.harness();
        return failed.withFacts(new RunFailureFacts(FailureText.clean(scrub, harness.code()),
                FailureText.clean(scrub, harness.message()), identifier(scrub, harness.sessionId()),
                identifier(scrub, report.requestId()), RunFailureFacts.orNone(failed.facts()).pushed()));
    }

    /** A vendor's words for the detail, cleaned as the parts are: the same text must not be safe in one and leak in the other. */
    String vendorText(RunCommand.ExecuteRun command, String text) {
        return FailureText.clean(scrubFor(command), text);
    }

    private static String identifier(SecretScrub scrub, String text) {
        return scrub.clean(ControlCharacters.strip(text));
    }

    /**
     * A unit the runtime could not create. Nothing started, so nothing was lost: RUNTIME_UNAVAILABLE, unless the arm
     * said more. A spec the arm refuses is BAD_COMMAND, since the same command is refused again; a unit whose image
     * could not be pulled is IMAGE_UNAVAILABLE. Both carry the arm's own detail.
     */
    public RunResult.RunFailed ofCreateFailure(RunCommand.ExecuteRun command, RuntimeException failure) {
        if (failure instanceof UnitRefusedException refused) {
            return of(command, RunFailureCause.BAD_COMMAND.name(), refused.detail());
        }
        if (failure instanceof UnitNotStartedException notStarted) {
            RunFailureCause cause = notStarted.imageProblem() ? RunFailureCause.IMAGE_UNAVAILABLE
                    : RunFailureCause.RUNTIME_UNAVAILABLE;
            return of(command, cause.name(), notStarted.detail());
        }
        return of(command, RunFailureCause.RUNTIME_UNAVAILABLE.name(),
                failure.getClass().getSimpleName() + ": " + failure.getMessage());
    }

    /** Publication may use a rotated identity. Redact it as well as the original build secrets. */
    public RunResult.RunFailed ofPublication(RunCommand.ExecuteRun command, RunCommand.PublishWorkRun publication,
                                             String cause, String detail) {
        // A failed current-credential read propagates to retained publication recovery. It must
        // never turn potentially credential-bearing publisher text into an emitted failure.
        return of(command, cause, scrubForPublication(command, publication).clean(detail));
    }

    /**
     * The forge credential a publication runs with — the CURRENT one its permit carries, which may have
     * been rotated since the build and so be absent from {@link #scrubFor}.
     */
    SecretScrub scrubForPublication(RunCommand.ExecuteRun command, RunCommand.PublishWorkRun publication) {
        Credentials.Scm scm = credentials.scm(command.runId(), publication.scmCredential());
        return SecretScrub.of(List.of(
                new SecretScrub.Credential(scm.readUsername(), scm.readSecret()),
                new SecretScrub.Credential(scm.writeUsername(), scm.writeSecret())));
    }

    /**
     * Every credential this run was given, decrypted only to redact it from a failure detail.
     *
     * <p>Decrypted on the failure path rather than held for the run's life: failures are rare, so
     * the plaintext lives no longer than the string it is cleaning.
     *
     * <p><b>Both credentials, and independently.</b> The model key rides the same container create
     * request as the machine account's token, so scrubbing one half of an environment and not the
     * other is a distinction nothing downstream makes. Decrypting them in one block meant a single
     * failure disarmed the scrub for both, which is the opposite of what a defence in depth should
     * do when part of it breaks.
     *
     * <p>Package-visible because the transcript needs the same scrub. The agent runs at full
     * access and writes tool output the harness relays verbatim, so a call as ordinary as
     * {@code printenv} puts the model key into a tool result — and the transcript is read by a
     * viewer. EXECUTION-LAYER.md requires credentials to be redacted from every event, artefact and
     * transcript before it leaves the worker; before this, only failure details were.
     *
     * <p>Each catch is silent about what failed. Naming the credential that would not decrypt, or
     * logging the exception carrying it, is itself a way for one to reach a log line. The
     * degradation is reported once, below, without either.
     */
    SecretScrub scrubFor(RunCommand.ExecuteRun command) {
        List<SecretScrub.Credential> forms = new ArrayList<>();
        try {
            Credentials.Scm scm = credentials.scm(command.runId(), command.scmCredential());
            // EACH secret with ITS OWN username. The comment below has always said this, and the
            // code paired both secrets with readUsername -- so on a deployment that issues two
            // accounts the write token's base64 form was base64(readUser:writeSecret), a string
            // that appears on no wire. Exactly the defect this class already records for the
            // proxy credential, in the same method, two credentials apart.
            forms.add(new SecretScrub.Credential(scm.readUsername(), scm.readSecret()));
            forms.add(new SecretScrub.Credential(scm.writeUsername(), scm.writeSecret()));
        } catch (RuntimeException undecryptable) {
            LOG.warnf("run %s: the machine account's credentials could not be decrypted to redact "
                    + "them; this run's failure details are unscrubbed for it", command.runId());
        }
        try {
            // No username: an API key rides a Bearer header, not a Basic pair, so a base64 form
            // built for it would match nothing.
            for (String secret : credentials.harnessEnv(command.runId(), command.harnessCredential(),
                    command.harnessSignIn()).values()) {
                // A sign-in file is scrubbed token by token as well as whole (M3.5 part F).
                for (String form : command.harnessSignIn() ? Credentials.signInSecrets(secret) : java.util.List.of(secret))
                    forms.add(new SecretScrub.Credential(null, form));
            }
        } catch (RuntimeException undecryptable) {
            LOG.warnf("run %s: the harness credential could not be decrypted to redact it; this "
                    + "run's failure details are unscrubbed for it", command.runId());
        }
        // The deployment credential, not the run's: a corporate proxy URL may carry basic auth,
        // it is set in every container, and git and curl quote the URL they tried. Added here
        // rather than at each call site so the transcript and the failure detail are covered by
        // the one scrub that already covers both.
        //
        // GUARDED like the two above it, and that symmetry was missing. This call reaches a URL
        // an operator typed, so it is the likeliest of the three to fault -- and unguarded, one
        // bad proxy value disarmed the SCM and harness scrub too, which is the opposite of the
        // per-credential degradation this method documents.
        try {
            forms.addAll(enterprise.proxyCredentials());
        } catch (RuntimeException underivable) {
            LOG.warnf("run %s: the proxy credential could not be derived to redact it; this run's "
                    + "failure details are unscrubbed for it", command.runId());
        }
        // Defence in depth: nothing places this on a container and no daemon pull error echoes
        // it, so it reaches no surface today. It is a credential this deployment holds, and the
        // cost of covering it is one entry.
        enterprise.registryCredential().ifPresent(registry ->
                forms.add(new SecretScrub.Credential(registry.username(), registry.secret())));
        return forms.isEmpty() ? SecretScrub.none() : SecretScrub.of(forms);
    }

    /**
     * Bound a failure detail.
     *
     * <p>Package-visible so the orphan watchdog can use it. That path reports on a run it holds no
     * COMMAND for, so it cannot decrypt that run's credentials and cannot scrub them — and it has
     * no need to: its details are the runtime's own constants plus an exception class name and a
     * run id, none of which can carry one. The LENGTH bound applies regardless, because
     * {@code failure_detail} is a TEXT column with no bound of its own and the runtime's detail is
     * not text this module authors.
     */
    static String clip(String detail) {
        if (detail == null || detail.length() <= MAX_DETAIL_CHARS) {
            return detail;
        }
        return detail.substring(0, MAX_DETAIL_CHARS - CLIPPED.length()) + CLIPPED;
    }
}
