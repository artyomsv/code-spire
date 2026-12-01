package dev.codespire.runtime;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * The one way an arm hands a {@link SignInStep} to its caller. A step is news, not a condition of the start: the
 * caller's consumer may send it over a broker that blocks or fails, and a sign-in the operator is about to approve
 * must not end because a progress line could not be sent. So a consumer that throws is logged and the start goes on.
 */
public final class SignInStepSink {

    private static final System.Logger LOG = System.getLogger(SignInStepSink.class.getName());

    private SignInStepSink() {
    }

    /** {@code steps}, with every exception it throws logged by the step and the exception's class, and ignored. */
    public static Consumer<SignInStep> guarded(Consumer<SignInStep> steps) {
        Objects.requireNonNull(steps, "steps");
        return step -> {
            try {
                steps.accept(step);
            } catch (RuntimeException notSent) {
                // The class only: a message can carry what the consumer was sending.
                LOG.log(System.Logger.Level.WARNING, "sign-in step " + step.name() + " was not reported ("
                        + notSent.getClass().getSimpleName() + "); the start goes on");
            }
        };
    }
}
