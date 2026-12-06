package dev.codespire.orchestrator.review.agents;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** A review whose repository row is gone reads Economy and Post what finished, so nothing fans out on a guess (V130). */
@QuarkusTest
class ReviewAgentSettingsTest {

    @Inject
    ReviewAgentSettings settings;

    @Test
    void aMissingRowIsTheDefault() {
        assertEquals(ReviewAgentSettings.Shape.DEFAULT, settings.of(UUID.randomUUID()));
    }
}
