package dev.codespire.contract.work;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A person let a build go on although its checks did not run (ADR-046, amended 2026-12-20). It never makes the
 * verification a pass: the result stays UNVERIFIED, and this says who accepted it, when, why and on which gate.
 *
 * @param gateId the verify result gate the person answered
 * @param resolver the verified operator who accepted
 * @param note why the operator accepted; required, because nothing else explains an unverified delivery later
 */
public record WorkAcceptance(UUID gateId, String resolver, String note, Instant at) {
    /** Long enough for a reason, short enough for a pull request line and a history row. */
    public static final int MAX_NOTE_CHARS = 1000;

    public WorkAcceptance {
        Objects.requireNonNull(gateId, "An acceptance names its gate");
        Objects.requireNonNull(at, "An acceptance names its time");
        if (resolver == null || resolver.isBlank()) throw new IllegalArgumentException("An acceptance names the operator who accepted");
        if (note == null || note.isBlank()) throw new IllegalArgumentException("An acceptance needs a note that says why");
        if (note.length() > MAX_NOTE_CHARS) throw new IllegalArgumentException("An acceptance note has at most " + MAX_NOTE_CHARS + " characters");
    }
}
