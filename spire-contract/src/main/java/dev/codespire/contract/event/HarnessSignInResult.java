package dev.codespire.contract.event;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * What the trusted sign-in unit reports back (M3.5 part F). Rides {@code cs.harness-sign-in-results},
 * keyed by {@code signInId}.
 *
 * <p>Two of these are mid-flight rather than terminal, which {@code RunResult} already does with
 * {@code RunStarted} and {@code RunWorkReady}: the operator cannot act until the unit has told them
 * where to go and what to type, and that happens while the unit is still waiting.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
        @JsonSubTypes.Type(value = HarnessSignInResult.Prompted.class, name = "Prompted"),
        @JsonSubTypes.Type(value = HarnessSignInResult.Completed.class, name = "Completed"),
        @JsonSubTypes.Type(value = HarnessSignInResult.Failed.class, name = "Failed"),
        @JsonSubTypes.Type(value = HarnessSignInResult.Progress.class, name = "Progress")
})
public sealed interface HarnessSignInResult {

    String signInId();

    /**
     * The AAD the sealed sign-in is bound to.
     *
     * <p>Bound to the sign-in rather than to the harness or the deployment, for the reason
     * {@code RunCommand} binds a run's credentials to its run id: a ciphertext lifted from one result
     * cannot be replayed as the answer to another sign-in.
     */
    static String sealedAad(String signInId) {
        return "harness-sign-in:" + Objects.requireNonNull(signInId, "signInId");
    }

    /**
     * What the operator must do, and by when.
     *
     * <p>None of these three is a secret. The code authorizes nothing on its own — only the account
     * holder can approve it, and only the unit that started the flow can collect the result — so it is
     * shown on screen on purpose. It is still short-lived and single-use, and the screen says so.
     *
     * @param verificationUri where to go. Reported by the CLI rather than held as a constant here, so a
     *     vendor that moves the page moves it once.
     * @param expiresAt when the code stops working, so the screen can count down rather than leave an
     *     operator typing a dead code.
     */
    record Prompted(String signInId, String verificationUri, String userCode, Instant expiresAt)
            implements HarnessSignInResult {

        public Prompted {
            if (signInId == null || signInId.isBlank()) throw new IllegalArgumentException("A sign-in id is required");
            if (verificationUri == null || !verificationUri.startsWith("https://"))
                throw new IllegalArgumentException("A verification link must be https; an operator is being"
                        + " asked to type their account credentials into whatever this points at");
            if (userCode == null || userCode.isBlank()) throw new IllegalArgumentException("A one-time code is required");
            Objects.requireNonNull(expiresAt, "A code the screen cannot count down is a code someone types too late");
        }
    }

    /**
     * The operator approved it and the unit has a sign-in.
     *
     * @param sealedAuth the bytes the CLI wrote, Tink-sealed under {@link #sealedAad}. Opaque here on
     *     purpose: the fields inside are the vendor's, this build has measured only {@code auth_mode},
     *     and a record that named the rest would be naming fields nobody has seen.
     * @param authMode the one field that HAS been measured, so the orchestrator can refuse a sign-in
     *     that came back as an API key without opening the sealed bytes on the wire path.
     * @param identity what {@code codex login status} printed, already masked by the unit. Display only.
     *     Never an e-mail address: the unit strips anything of that shape before it leaves, because an
     *     address must not be logged or persisted anywhere in this system.
     */
    record Completed(String signInId, String sealedAuth, String authMode, String identity)
            implements HarnessSignInResult {

        public Completed {
            if (signInId == null || signInId.isBlank()) throw new IllegalArgumentException("A sign-in id is required");
            if (sealedAuth == null || sealedAuth.isBlank()) throw new IllegalArgumentException("A completed sign-in carries its sealed bytes");
            if (authMode == null || authMode.isBlank()) throw new IllegalArgumentException("A completed sign-in says which mode it is");
            Objects.requireNonNull(identity, "A sign-in nobody can identify on screen cannot be managed");
        }

        /** Redacts the sealed bytes. A ciphertext in a log is still a credential in a log. */
        @Override
        public String toString() {
            return "Completed[signInId=" + signInId + ", authMode=" + authMode + ", identity=" + identity
                    + ", sealedAuth=***]";
        }
    }

    /**
     * It did not happen, and the screen says why rather than spinning.
     *
     * @param cause a stable reason a screen can map to a sentence, not a vendor message
     */
    record Failed(String signInId, String cause, String detail) implements HarnessSignInResult {

        /** Nobody approved the code before it expired. */
        public static final String EXPIRED = "sign_in_expired";
        /** The operator, or a restart, stopped it. */
        public static final String CANCELLED = "sign_in_cancelled";
        /** The unit could not be started, or died. Distinct from expiry: one is a fault, one is a choice. */
        public static final String UNIT_FAILED = "sign_in_unit_failed";
        /** The CLI signed in, but as an API key rather than a subscription. */
        public static final String WRONG_MODE = "sign_in_wrong_mode";
        /** No worker picked the sign-in up before its wait ran out, re-sends included. */
        public static final String NOT_STARTED = "sign_in_not_started";
        /** The run worker holding the sign-in was lost, so nobody is left to finish it. */
        public static final String WORKER_LOST = "worker_lost";
        /** The run worker holding the sign-in was stopped on purpose, and took the sign-in down with it. */
        public static final String WORKER_STOPPED = "worker_stopped";

        public Failed {
            if (signInId == null || signInId.isBlank()) throw new IllegalArgumentException("A sign-in id is required");
            if (cause == null || cause.isBlank()) throw new IllegalArgumentException("A failure names its rule");
            Objects.requireNonNull(detail, "detail may be empty, but not absent");
        }
    }

    /**
     * Where the unit has got to, so the screen can say more than "starting" while the operator waits.
     * Mid-flight like {@link Prompted}: it changes nothing a sign-in is, only what is shown about it.
     *
     * @param step one of the step constants below, as a wire string
     * @param at when the unit reached the step
     */
    record Progress(String signInId, String step, Instant at) implements HarnessSignInResult {

        public static final String UNIT_CREATED = "UNIT_CREATED";
        public static final String PLACED = "SCHEDULED";
        public static final String SEAL_RUNNING = "SEAL_RUNNING";
        public static final String SEAL_PASSED = "SEAL_PASSED";
        public static final String TOOL_STARTING = "TOOL_STARTING";
        public static final String WAITING_FOR_CODE = "WAITING_FOR_CODE";
        public static final String WAITING_FOR_APPROVAL = "WAITING_FOR_APPROVAL";
        public static final String COLLECTING = "COLLECTING";

        /** The steps in the order a sign-in reaches them; a step never moves backwards along it. */
        public static final List<String> ORDER = List.of(UNIT_CREATED, PLACED, SEAL_RUNNING,
                SEAL_PASSED, TOOL_STARTING, WAITING_FOR_CODE, WAITING_FOR_APPROVAL, COLLECTING);

        public Progress {
            if (signInId == null || signInId.isBlank()) throw new IllegalArgumentException("A sign-in id is required");
            if (step == null || step.isBlank()) throw new IllegalArgumentException("A progress report names its step");
            Objects.requireNonNull(at, "A progress report says when");
        }
    }
}
