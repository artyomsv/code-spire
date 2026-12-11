package dev.codespire.contract.scm;

/**
 * Who resolved a review thread on the forge: {@code actorId} is the forge's stable user id, {@code handle} the login
 * seen at the read. Read for the bot's own threads only (round-aware re-review, slice 3).
 */
public record ThreadResolvedBy(String actorId, String handle) {
}
