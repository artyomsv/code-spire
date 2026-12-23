package dev.codespire.orchestrator.attention;

import io.quarkus.test.security.TestSecurity;
import dev.codespire.contract.attention.AttentionView;
import dev.codespire.orchestrator.factory.TestPoolKeys;
import dev.codespire.orchestrator.llm.LlmProviderRegistry;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** An API key that its vendor refused is a row on the panel, while something could pick it. */
@QuarkusTest
@TestSecurity(user = "test-admin", roles = {"spire-viewer", "spire-admin"})
class RefusedKeyAttentionTest extends AttentionQueriesFixture {

    @Inject
    LlmProviderRegistry providers;

    /** This run's own name: a key an earlier test erased keeps its label. */
    private final String refusedKey = "TEST-refused-key-" + UUID.randomUUID();

    /** Every test here ends with a provider that has live keys. Another suite could not delete it. */
    @AfterEach
    void leaveNothingConfigured() {
        reset();
    }

    /** A refused API key is a row named after the key. Its link opens the page alone: a provider's form has no key. */
    @Test
    void aRefusedApiKeyNamesTheKeyAndLinksToTheKeys() {
        TestPoolKeys.addTo(keyedProvider(refusedKey), "TEST-good-key-" + UUID.randomUUID(), "TEST-key");
        sql("UPDATE harness_credential SET rejected_at = now() WHERE label = '" + refusedKey + "'");

        AttentionView row = queries.collect().stream()
                .filter(v -> "CREDENTIAL_REJECTED".equals(v.code()))
                .findFirst().orElseThrow();

        assertEquals(refusedKey, row.subject());
        assertEquals(AttentionView.Severity.WARNING, row.severity());
        assertEquals("/settings/ai-providers", row.action());
        assertTrue(row.message().contains("TEST-llm"), row.message());
    }

    /** Only a key that something could pick is worth a row: off, or under a switched-off provider, it is not. */
    @Test
    void aRefusedKeyThatIsOutOfUseIsNotReported() {
        UUID provider = keyedProvider(refusedKey);
        assertFalse(codes().contains("CREDENTIAL_REJECTED"), "a key that was not refused");

        sql("UPDATE harness_credential SET rejected_at = now(), enabled = FALSE WHERE label = '" + refusedKey + "'");
        assertFalse(codes().contains("CREDENTIAL_REJECTED"), "a switched-off key");

        sql("UPDATE harness_credential SET enabled = TRUE WHERE label = '" + refusedKey + "'");
        sql("UPDATE llm_provider SET enabled = FALSE WHERE id = '" + provider + "'");
        assertFalse(codes().contains("CREDENTIAL_REJECTED"), "a key of a switched-off provider");
    }

    /** The configured default provider with one key of this label. */
    private UUID keyedProvider(String label) {
        insertLlmProvider(TestLlmProvider.enabledDefault("TEST-llm"));
        insertScmProvider("TEST-scm", "acct-1", "test-bot");
        UUID provider = providers.list().stream().filter(p -> p.name().equals("TEST-llm"))
                .map(p -> UUID.fromString(p.id())).findFirst().orElseThrow();
        TestPoolKeys.addTo(provider, label, "TEST-key");
        return provider;
    }
}
