package dev.codespire.orchestrator.dlq;

import java.util.UUID;

/** The identity and replay fields captured once from a dead-letter delivery. */
public record DlqInsert(UUID id, String kafkaKey, String messageType, String originalTopic,
                        String reason, String payload) {
}
