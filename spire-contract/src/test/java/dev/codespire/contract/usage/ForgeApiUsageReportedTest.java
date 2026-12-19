package dev.codespire.contract.usage;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import dev.codespire.contract.context.ContextCredential;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ForgeApiUsageReportedTest {

    private static final Instant T0 = Instant.parse("2026-12-19T10:00:00Z");
    private static final String SOURCE = "scm|api.example.invalid|TEST-1";

    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());

    @Test
    void aMessageSurvivesTheWire() throws Exception {
        ForgeApiUsageReported sent = new ForgeApiUsageReported("TEST-service-1", T0, T0.plusSeconds(60),
                List.of(new ForgeApiUsageReported.Count(SOURCE, "GET", "/repos/{}/{}/pulls/{}", "2xx", 3, 0)),
                List.of(new ForgeApiUsageReported.Limit(SOURCE, "core", 5000, 4990, 10, T0.plusSeconds(3600), T0)),
                List.of(new ForgeApiUsageReported.Refusal(SOURCE, "unknown", T0, 60, null)));

        ForgeApiUsageReported read = mapper.readValue(mapper.writeValueAsString(sent), ForgeApiUsageReported.class);

        assertEquals(sent, read);
    }

    @Test
    void aMessageWithNoListsReadsAsEmptyLists() throws Exception {
        ForgeApiUsageReported read = mapper.readValue(
                "{\"instanceId\":\"TEST-service-1\",\"windowStart\":\"2026-12-19T10:00:00Z\","
                        + "\"windowEnd\":\"2026-12-19T10:01:00Z\"}", ForgeApiUsageReported.class);

        assertTrue(read.counts().isEmpty());
        assertTrue(read.limits().isEmpty());
        assertTrue(read.refusals().isEmpty());
    }

    @Test
    void aContextCredentialFromAnOlderOrchestratorHasNoProviderId() throws Exception {
        ContextCredential read = mapper.readValue("{\"type\":\"github-issues\",\"platform\":\"github\","
                + "\"baseUrl\":\"https://api.example.invalid\",\"authKind\":\"bearer\",\"username\":\"\","
                + "\"secret\":\"TEST-secret\",\"projectKeys\":\"\"}", ContextCredential.class);

        assertNull(read.providerId());
        assertEquals("github-issues", read.type());
    }

    @Test
    void aContextCredentialCarriesItsProviderIdOverTheWireAndThroughItsWithers() throws Exception {
        ContextCredential sent = new ContextCredential("github-issues", "github", "https://api.example.invalid", "bearer",
                "", "TEST-secret", "").withProviderId("TEST-provider");

        ContextCredential read = mapper.readValue(mapper.writeValueAsString(sent), ContextCredential.class);

        assertEquals("TEST-provider", read.providerId());
        assertEquals("TEST-provider", read.withProjectKeys("ACME").providerId());
        assertEquals("ACME", read.withProjectKeys("ACME").projectKeys());
    }
}
