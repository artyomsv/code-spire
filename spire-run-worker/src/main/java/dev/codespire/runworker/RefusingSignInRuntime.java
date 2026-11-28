package dev.codespire.runworker;

import dev.codespire.runtime.RuntimeType;
import dev.codespire.runtime.SignInRuntime;
import dev.codespire.runtime.SignInUnitSpec;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * The sign-in arm of a runtime that has none yet: every start is refused with the reason, and there is never a unit to
 * find, wait for, read or remove. The sign-in worker reports the refusal to the operator as a failed sign-in.
 */
final class RefusingSignInRuntime implements SignInRuntime {

    private final RuntimeType type;

    private final String reason;

    RefusingSignInRuntime(RuntimeType type, String reason) {
        this.type = type;
        this.reason = reason;
    }

    @Override
    public RuntimeType type() {
        return type;
    }

    @Override
    public Handle start(SignInUnitSpec spec, Consumer<String> lines) {
        throw new UnsupportedOperationException(reason);
    }

    @Override
    public Exit awaitExit(Handle handle, Duration within) {
        return new Exit.Unobservable(reason);
    }

    @Override
    public Optional<byte[]> result(Handle handle, String resultPath) {
        return Optional.empty();
    }

    @Override
    public void cancel(Handle handle) {
        // Nothing was started, so there is nothing to stop.
    }

    @Override
    public boolean destroy(Handle handle) {
        return true;
    }

    @Override
    public Optional<Handle> find(String unitId) {
        return Optional.empty();
    }

    @Override
    public List<Handle> discover(Duration olderThan) {
        return List.of();
    }
}
