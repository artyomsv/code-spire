package dev.codespire.orchestrator.llm;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * A {@link ReviewKeyUse} test fake: the round's key in memory, none unless a test records one. Every method is
 * overridden because every charge and every key pick reaches them, and the real ones open a database.
 */
public class InMemoryKeyUse extends ReviewKeyUse {

    private final Map<String, UUID> keys = new HashMap<>();

    @Override
    public Optional<UUID> keyOf(String reviewId, String slot) {
        return Optional.ofNullable(keys.get(reviewId + "|" + slot));
    }

    @Override
    public void recordSent(String reviewId, String callSlot, UUID keyId) {
        keys.put(reviewId + "|" + callSlot, keyId);
    }

    @Override
    public UUID record(String reviewId, String slot, UUID keyId) {
        keys.put(reviewId + "|" + slot, keyId);
        return keyId;
    }
}
