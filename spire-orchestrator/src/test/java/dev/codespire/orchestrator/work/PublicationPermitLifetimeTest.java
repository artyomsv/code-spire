package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import org.junit.jupiter.api.Test;

/** The bounds of a publication permit's lifetime, and the expiry it gives. */
class PublicationPermitLifetimeTest {
    private static final Instant ISSUED = Instant.parse("2026-12-18T12:00:00Z");

    @Test
    void thePermitExpiresTheConfiguredTimeAfterItWasIssued() {
        PublicationPermitLifetime lifetime = new PublicationPermitLifetime();
        assertEquals(ISSUED.plusSeconds(30), lifetime.expiryOf(ISSUED), "unset, it is what every permit had before");

        lifetime.use(300);

        assertEquals(ISSUED.plusSeconds(300), lifetime.expiryOf(ISSUED));
    }

    /** Its publisher downloads the build first. A longer configured time is not cut. */
    @Test
    void aBuildInABuildStoreGetsFiveMinutesAtLeast() {
        PublicationPermitLifetime lifetime = new PublicationPermitLifetime();
        assertEquals(ISSUED.plusSeconds(300), lifetime.expiryOfStored(ISSUED));

        lifetime.use(600);

        assertEquals(ISSUED.plusSeconds(600), lifetime.expiryOfStored(ISSUED));
    }

    @Test
    void theFloorAndTheCeilingAreAccepted() {
        assertDoesNotThrow(() -> PublicationPermitLifetime.verify(30));
        assertDoesNotThrow(() -> PublicationPermitLifetime.verify(3600));
    }

    /** Under the floor no publisher makes it; over the ceiling a revoked item may push an hour later. */
    @Test
    void aLifetimeOutsideTheBoundsStopsStartupAndNamesTheSetting() {
        for (long refused : new long[] {0, 29, 3601}) {
            IllegalStateException refusal = assertThrows(IllegalStateException.class,
                    () -> PublicationPermitLifetime.verify(refused));
            assertTrue(refusal.getMessage().contains("spire.work-publication-permit-seconds is " + refused),
                    refusal.getMessage());
        }
    }

    /** The check above does nothing for a deployment until startup calls it with the configured value. */
    @Test
    void startupChecksTheConfiguredLifetime() {
        PublicationPermitLifetime configured = new PublicationPermitLifetime();
        configured.seconds = 3601;

        assertThrows(IllegalStateException.class, () -> configured.check(null));

        configured.seconds = 300;
        assertDoesNotThrow(() -> configured.check(null));
    }

    @Test
    void aTestCannotSetALifetimeThatStartupWouldRefuse() {
        assertThrows(IllegalStateException.class, () -> new PublicationPermitLifetime().use(5));
    }
}
