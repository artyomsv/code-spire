package dev.codespire.runworker;

import dev.codespire.runtime.SignInStartFailed;

/**
 * The operator's sentence for a sign-in unit this worker created that failed before its tool ran. The reason token
 * travels as the result's reason; this is its detail, plain and with nothing from the arm's own message.
 */
final class OwnedStartFailure {

    private OwnedStartFailure() {
    }

    static String sentence(String reason) {
        return switch (reason) {
            case SignInStartFailed.IMAGE_UNAVAILABLE -> "the sign-in image could not be pulled; check the image and start again";
            case SignInStartFailed.POLICY_NOT_ENFORCED ->
                    "the sign-in unit's network policy did not hold, so the sign-in tool was not started";
            case SignInStartFailed.START_WINDOW_SPENT ->
                    "the sign-in unit did not start in time; its node may still be downloading the image, start again";
            default -> "the sign-in unit failed before the sign-in tool ran; start it again";
        };
    }
}
