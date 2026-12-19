package dev.codespire.orchestrator.usage;

import dev.codespire.contract.usage.ForgeApiUsageReported;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The read against the real tables and registries. */
@QuarkusTest
@TestSecurity(user = "test-viewer", roles = {"spire-viewer"})
class ForgeApiUsageReadTest {

    @Inject
    ForgeApiUsageResource resource;

    @Inject
    ForgeApiUsageStore store;

    @Test
    void anUnknownPeriodIsRefused() {
        assertThrows(BadRequestException.class, () -> resource.read("1y"));
    }

    @Test
    void aStoredCountIsReadInItsPeriodOnly() {
        String source = "scm|TEST-host|TEST-" + UUID.randomUUID();
        Instant twoDaysAgo = Instant.now().minus(2, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        store.store(new ForgeApiUsageReported("TEST-instance-read", twoDaysAgo, twoDaysAgo.plusSeconds(60),
                List.of(new ForgeApiUsageReported.Count(source, "GET", "/user", "2xx", 6, 0)), List.of(), List.of()));

        assertTrue(resource.read("24h").accounts().stream().noneMatch(account -> account.source().equals(source)));
        ForgeApiUsageResource.Account account = resource.read("7d").accounts().stream()
                .filter(candidate -> candidate.source().equals(source)).findFirst().orElseThrow();
        assertEquals(6, account.calls());
        assertTrue(account.label().startsWith("Removed account ("));
    }
}
