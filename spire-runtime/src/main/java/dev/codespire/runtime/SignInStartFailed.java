package dev.codespire.runtime;

import java.util.Objects;

/**
 * A sign-in start failed after its unit was created by that start: a fact about this sign-in, which its caller owns
 * and may report. A failure before the unit exists, or once another start holds it, is never this type, because the
 * caller cannot tell whether another worker runs the sign-in.
 *
 * <p>The unit this start made is removed before this is thrown. The reason is one of the tokens below; the message is
 * the detail for a log and never carries a credential.
 */
public final class SignInStartFailed extends RuntimeException {

    /** The image of the unit cannot be pulled. */
    public static final String IMAGE_UNAVAILABLE = "image_unavailable";

    /** The unit's network seal did not hold, so the command never started. */
    public static final String POLICY_NOT_ENFORCED = "policy_not_enforced";

    /** The command did not start within the time the caller gave the start. */
    public static final String START_WINDOW_SPENT = "start_window_spent";

    /** Any other failure of the unit before its command ran. */
    public static final String UNIT_FAILED = "sign_in_unit_failed";

    private final String reason;

    public SignInStartFailed(String reason, String message) {
        super(message, null, false, true);
        this.reason = Objects.requireNonNull(reason, "reason");
    }

    public String reason() {
        return reason;
    }
}
