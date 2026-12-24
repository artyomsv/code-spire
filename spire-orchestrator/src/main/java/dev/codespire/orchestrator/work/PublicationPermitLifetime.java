package dev.codespire.orchestrator.work;

import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import java.time.Instant;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * How long a publication permit is valid. The permit is a lease: the publisher refuses to push after it, and delivery
 * stops the item then. It has to cover everything between the claim and the push: the control record, and on an arm
 * that starts a publisher of its own for a permit, that publisher's start and its clone.
 *
 * <p>It is also how long a push may still land after the item lost its authority, on an arm that cannot stop a
 * publisher that has started. So it is a number an operator sets for the arm, with a floor and a ceiling.
 */
@ApplicationScoped
public class PublicationPermitLifetime {
    /** What every permit had before this was a setting. */
    static final long FLOOR_SECONDS = 30;

    /**
     * What a permit has at least when a build store has the build: its publisher downloads and opens the build first. The
     * run worker on Docker lets it read until 60 s before the end, the one on Kubernetes for half of the permit and 120 s
     * at most.
     */
    static final long STORED_FLOOR_SECONDS = 300;

    /** A lease of more than an hour is no lease. */
    static final long CEILING_SECONDS = 3600;

    @ConfigProperty(name = "spire.work-publication-permit-seconds")
    long seconds = FLOOR_SECONDS;

    void check(@Observes StartupEvent event) {
        verify(seconds);
    }

    static void verify(long seconds) {
        if (seconds < FLOOR_SECONDS || seconds > CEILING_SECONDS) {
            throw new IllegalStateException("spire.work-publication-permit-seconds is " + seconds + "; it must be from "
                    + FLOOR_SECONDS + " to " + CEILING_SECONDS + ". It is how long a publisher may take from an approved"
                    + " delivery to its push.");
        }
    }

    Instant expiryOf(Instant issued) {
        return issued.plusSeconds(seconds);
    }

    /** The same for a build that its publisher may have to read from a build store. */
    Instant expiryOfStored(Instant issued) {
        return issued.plusSeconds(Math.max(seconds, STORED_FLOOR_SECONDS));
    }

    /** For a test that needs another lifetime than the configured one; checked as the configured one is. */
    void use(long otherSeconds) {
        verify(otherSeconds);
        seconds = otherSeconds;
    }
}
