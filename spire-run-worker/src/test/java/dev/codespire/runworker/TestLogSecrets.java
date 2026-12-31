package dev.codespire.runworker;

import dev.codespire.secrets.SecretScrub;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Distinct fake values per registration so one scrub cannot hide another's disappearance. */
final class TestLogSecrets implements AutoCloseable {
    private final Map<String, String> values = new HashMap<>();

    void hold(String key) {
        String value = "TEST-log-" + UUID.randomUUID();
        values.put(key, value);
        LiveSecrets.register(key, () -> SecretScrub.of(List.of(new SecretScrub.Credential(null, value))));
        assertProtected(key);
    }

    void assertProtected(String key) {
        assertTrue(LiveSecrets.holds(key));
        assertEquals(SecretScrub.REDACTED, LiveSecrets.clean(values.get(key)));
    }

    void assertForgotten(String key) {
        assertFalse(LiveSecrets.holds(key));
        assertEquals(values.get(key), LiveSecrets.clean(values.get(key)));
    }

    @Override
    public void close() {
        values.keySet().forEach(LiveSecrets::forget);
    }
}
