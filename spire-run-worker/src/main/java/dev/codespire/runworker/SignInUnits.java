package dev.codespire.runworker;

import dev.codespire.runtime.SignInRuntime;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * What this process knows about the sign-ins it runs: the units it claimed and owns, the step each owned unit has
 * reached, the cancels that came before their Start, and the units the shutdown stopped.
 *
 * <p>Ownership is the claim. A sign-in id is claimed before anything is created, so a duplicate Start loses here even
 * before the runtime is asked; the handle replaces the claim once the runtime has created the unit. Only an owner
 * reports steps, so a re-sent Start reaching a process that does not own the unit can never refresh a dead owner's
 * heartbeat or move the step back on screen.
 */
final class SignInUnits {

    /** A claim with no unit yet, so a duplicate loses the race even before anything is created. */
    private static final SignInRuntime.Handle CLAIMED = new SignInRuntime.Handle("claimed", "claimed");

    private final Map<String, SignInRuntime.Handle> running = new ConcurrentHashMap<>();

    private final Map<String, String> steps = new ConcurrentHashMap<>();

    /**
     * Cancels that arrived before the unit they cancel existed here. Without this the cancel found nothing, said so,
     * and the Start then created the unit anyway, so the operator's cancel did nothing.
     */
    private final Map<String, Instant> cancelled = new ConcurrentHashMap<>();

    private final Set<String> stopped = ConcurrentHashMap.newKeySet();

    private final AtomicBoolean stopping = new AtomicBoolean();

    /** @return true when this call claimed the sign-in; false when this process already holds it. */
    boolean claim(String signInId) {
        return running.putIfAbsent(signInId, CLAIMED) == null;
    }

    /** The runtime created the unit for a claimed sign-in: this process owns it now. */
    void own(String signInId, SignInRuntime.Handle handle) {
        running.put(signInId, handle);
    }

    /** The sign-in is over here, whatever its outcome. */
    void release(String signInId) {
        running.remove(signInId);
        steps.remove(signInId);
        stopped.remove(signInId);
    }

    /** True while this process claims or owns the sign-in. */
    boolean holds(String signInId) {
        return running.containsKey(signInId);
    }

    /** The unit this process created for the sign-in; empty while it is only claimed. */
    Optional<SignInRuntime.Handle> owned(String signInId) {
        SignInRuntime.Handle handle = running.get(signInId);
        return handle == null || handle == CLAIMED ? Optional.empty() : Optional.of(handle);
    }

    /** Every unit this process owns, by sign-in id; a claim with no unit yet is not one. */
    Map<String, SignInRuntime.Handle> ownedUnits() {
        Map<String, SignInRuntime.Handle> owned = new LinkedHashMap<>();
        running.forEach((signInId, handle) -> {
            if (handle != CLAIMED) owned.put(signInId, handle);
        });
        return owned;
    }

    /** Records the step a held sign-in reached; a sign-in this process does not hold records nothing. */
    void reached(String signInId, String step) {
        if (holds(signInId)) steps.put(signInId, step);
    }

    /**
     * The current step of every sign-in this process holds that has reached one, a claim still inside the runtime's
     * start included. What the heartbeat repeats.
     */
    Map<String, String> currentSteps() {
        return Map.copyOf(steps);
    }

    void rememberCancel(String signInId, Instant at) {
        cancelled.put(signInId, at);
    }

    /** @return true when a cancel for the sign-in was waiting, which this call consumed. */
    boolean takeCancel(String signInId) {
        return cancelled.remove(signInId) != null;
    }

    /** A cancel whose Start never arrived would otherwise be remembered for ever. */
    void forgetCancelsBefore(Instant cutoff) {
        cancelled.values().removeIf(at -> at.isBefore(cutoff));
    }

    /**
     * The shutdown answers for this sign-in, so its session must say nothing more.
     *
     * @return true for the first caller only, so the shutdown and a start finishing during it never both answer
     */
    boolean markStopped(String signInId) {
        return stopped.add(signInId);
    }

    /** The process is stopping: no Start is taken, and a start that finishes now stops its own unit. */
    void stopAll() {
        stopping.set(true);
    }

    boolean isStopping() {
        return stopping.get();
    }

    boolean isStopped(String signInId) {
        return stopped.contains(signInId);
    }
}
