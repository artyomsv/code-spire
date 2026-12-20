package dev.codespire.contract.work;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A build went on although its checks did not run (ADR-046, amended 2026-12-20). It never makes the verification a
 * pass: the result stays UNVERIFIED, and this says what let it go on. Either a person accepted it, and then the gate,
 * the operator and the note are all there; or the policy did ({@link #ofPolicy}), and then all three are null.
 *
 * @param gateId the verify result gate the person answered
 * @param resolver the verified operator who accepted
 * @param note why the operator accepted; required of a person, because nothing else explains the delivery later
 */
public record WorkAcceptance(UUID gateId, String resolver, String note, Instant at) {
    /** Long enough for a reason, short enough for a pull request line and a history row. */
    public static final int MAX_NOTE_CHARS = 1000;

    public WorkAcceptance {
        Objects.requireNonNull(at, "An acceptance names its time");
        if (gateId != null || resolver != null || note != null) requirePerson(gateId, resolver, note);
    }

    /** The profile runs verify by itself and the item has no check commands, so nobody was asked. */
    public static WorkAcceptance ofPolicy(Instant at) {
        return new WorkAcceptance(null, null, null, at);
    }

    /** Whether the policy let the build go on, rather than a person. */
    public boolean byPolicy() {
        return gateId == null;
    }

    private static void requirePerson(UUID gateId, String resolver, String note) {
        Objects.requireNonNull(gateId, "An acceptance names its gate");
        if (resolver == null || resolver.isBlank()) throw new IllegalArgumentException("An acceptance names the operator who accepted");
        if (note == null || note.isBlank()) throw new IllegalArgumentException("An acceptance needs a note that says why");
        if (note.length() > MAX_NOTE_CHARS) throw new IllegalArgumentException("An acceptance note has at most " + MAX_NOTE_CHARS + " characters");
    }
}
