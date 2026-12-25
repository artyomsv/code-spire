package dev.codespire.orchestrator.factory;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The counts are of the keys that may pay the harness, and to read them is not to use one. */
@QuarkusTest
class HarnessKeyHealthTest extends HarnessPoolFixture {

    @Inject
    HarnessKeyHealth health;

    @Test
    void onlyKeysThatMayPayTheHarnessAreCountedAndNoneIsUsed() {
        UUID key = member("health");

        assertEquals(1, health.of("codex").members());
        assertEquals(0, health.of("claude_code").members(), "an OpenAI key pays no Claude Code run");
        assertNull(column(key, "last_used_at"));
    }
}
