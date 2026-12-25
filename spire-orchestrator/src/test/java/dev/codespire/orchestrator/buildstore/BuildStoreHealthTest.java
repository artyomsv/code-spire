package dev.codespire.orchestrator.buildstore;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.head;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.tomakehurst.wiremock.WireMockServer;
import dev.codespire.objectstore.StoreConnection;
import dev.codespire.objectstore.StoreKeys;
import dev.codespire.objectstore.StoreLocation;
import dev.codespire.objectstore.TestAddresses;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Which answers of a store let a delivery go on, and how often it is asked. */
class BuildStoreHealthTest {

    private static final UUID STORE = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final String RUN = "run::TEST-run:1";

    private final List<UUID> asked = new ArrayList<>();
    private boolean isUp;
    private Runnable whileAsking = () -> { };
    private long now = Long.MAX_VALUE - 5; // The clock may pass its largest value.

    private final BuildStoreHealth health = new BuildStoreHealth() {
        @Override
        boolean ask(UUID storeId, String name) {
            asked.add(storeId);
            whileAsking.run();
            return isUp;
        }

        @Override
        long nanoTime() {
            return now;
        }
    };

    private void pass(Duration time) {
        now += time.toNanos();
    }

    @Test
    void aStoreIsAskedOnceAMinuteForAllItsBuilds() {
        assertFalse(health.isAnswering(STORE, RUN));
        isUp = true;
        pass(Duration.ofSeconds(59));
        assertFalse(health.isAnswering(STORE, "run::TEST-another:1"));
        assertEquals(List.of(STORE), asked);

        pass(Duration.ofSeconds(1));

        assertTrue(health.isAnswering(STORE, RUN));
        assertEquals(List.of(STORE, STORE), asked);
    }

    @Test
    void oneSilentStoreSaysNothingAboutAnother() {
        assertFalse(health.isAnswering(STORE, RUN));
        isUp = true;

        assertTrue(health.isAnswering(OTHER, RUN));
    }

    @Test
    void whatARunWorkerSawCountsForAMinuteToo() {
        isUp = true;
        assertTrue(health.isAnswering(STORE, RUN));

        health.notAnswering(STORE);

        assertFalse(health.isAnswering(STORE, RUN));
        pass(Duration.ofMinutes(1));
        assertTrue(health.isAnswering(STORE, RUN));
    }

    /** The answer to an older question does not undo it. */
    @Test
    void whatARunWorkerReportsDuringAQuestionCounts() {
        isUp = true;
        whileAsking = () -> health.notAnswering(STORE);

        assertFalse(health.isAnswering(STORE, RUN));
        whileAsking = () -> { };
        assertFalse(health.isAnswering(STORE, RUN));
        assertEquals(List.of(STORE), asked);
    }

    /** A missing object is for the run worker to report. Everything that is no clear answer holds the delivery. */
    @ParameterizedTest
    @CsvSource({"200, true", "404, true", "403, false", "500, false", "301, false"})
    void onlyAClearAnswerLetsADeliveryGoOn(int status, boolean goesOn) {
        WireMockServer server = new WireMockServer(options().dynamicPort());
        server.start();
        try {
            server.stubFor(head(anyUrl()).willReturn(aResponse().withStatus(status).withHeader("Content-Length", "3")));
            StoreLocation place = new StoreLocation("http://" + TestAddresses.ofThisMachine() + ":" + server.port(), "",
                    "test-bucket", "", true);
            var probe = asking(new StoreConnection(place, new StoreKeys("TEST-access", "TEST-secret")));
            assertEquals(goesOn, probe.isAnswering(STORE, RUN));
            assertEquals(status == 200, probe.hasCheckpoint(STORE, RUN));
        } finally {
            server.stop();
        }
    }

    @Test
    void aStoreWhoseKeysCannotBeReadHoldsTheDelivery() {
        assertFalse(asking(null).isAnswering(STORE, RUN));
        assertFalse(asking(null).hasCheckpoint(STORE, RUN));
    }

    private static BuildStoreHealth asking(StoreConnection connection) {
        BuildStoreHealth real = new BuildStoreHealth();
        real.stores = new SealedBuildStores() {
            @Override
            Optional<StoreConnection> connection(UUID id) {
                return Optional.ofNullable(connection);
            }
        };
        return real;
    }
}
