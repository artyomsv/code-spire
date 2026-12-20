package dev.codespire.contract.work;

import java.util.Objects;
import java.util.UUID;

/**
 * An authenticated channel constructs this command after measuring its own authority.
 *
 * @param acceptUnverified the answer accepts an unverified verify result as it is (ADR-046, amended 2026-12-20). Only
 *     a dashboard operator gives it, with a note: a tracker command and a pull request review carry none.
 */
public record ResolveGate(UUID gateId, long expectedVersion, String key, boolean approve,
                          String note, String resolver, Channel channel, long generation, String artifact,
                          boolean acceptUnverified) {
    public enum Channel { DASHBOARD, TRACKER, PR_REVIEW }
    /** Every answer but an acceptance. */
    public ResolveGate(UUID gateId, long expectedVersion, String key, boolean approve,
                       String note, String resolver, Channel channel, long generation, String artifact) {
        this(gateId, expectedVersion, key, approve, note, resolver, channel, generation, artifact, false);
    }
    public ResolveGate {
        if (acceptUnverified && (!approve || channel != Channel.DASHBOARD || note == null || note.isBlank()))
            throw new IllegalArgumentException("Only a dashboard operator accepts an unverified result, and with a note");
        Objects.requireNonNull(gateId, "A gate is required");
        Objects.requireNonNull(channel, "An answer channel is required");
        if (expectedVersion < 1 || generation < 1 || key == null || key.isBlank()
                || resolver == null || resolver.isBlank())
            throw new IllegalArgumentException("A version, generation and decision identity are required");
    }
    public String channelName() { return channel.name().toLowerCase(java.util.Locale.ROOT); }
}
