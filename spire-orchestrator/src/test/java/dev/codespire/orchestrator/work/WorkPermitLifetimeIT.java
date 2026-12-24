package dev.codespire.orchestrator.work;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkPublicationPermit;
import dev.codespire.orchestrator.factory.RunLaunch;
import dev.codespire.orchestrator.factory.RunResultSaga;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The lease a delivery gives its publisher is the configured one, on the wire and in the stored effect. A publisher
 * that starts a pod for a permit needs more than the 30 seconds every permit had.
 */
@QuarkusTest
@TestSecurity(user = "TEST-delivery-admin", roles = "spire-admin")
class WorkPermitLifetimeIT extends WorkPreparedFixture {
    @Inject WorkDelivery delivery;
    @Inject PublicationPermitLifetime permitLifetime;
    @Inject RunResultSaga saga;
    final List<RunCommand.PublishWorkRun> permits = new ArrayList<>();

    @BeforeEach
    void recordPermits() {
        QuarkusMock.installMockForType(new WorkPublicationTransport() {
            @Override
            public RunLaunch.Outcome publish(RunCommand.PublishWorkRun command) {
                permits.add(command);
                return new RunLaunch.Dispatched();
            }

            @Override
            public void cancel(String id) {
                // No test here revokes a permit.
            }
        }, WorkPublicationTransport.class);
        forge.stubFor(get(urlPathEqualTo("/repos/" + scope + "/pulls")).willReturn(okJson("[]")));
    }

    /** An autonomous item, built and verified, at the point where delivery issues its permit. */
    UUID verifiedBuild() throws Exception {
        String id = admit("autonomous", 55);
        register(id);
        dispatcher.drain();
        RunCommand.ExecuteWorkRun command = heldCommands.getLast();
        saga.on(new RunResult.RunWorkReady(command.runId(), command.work(), "b".repeat(40), List.of("TEST-result"),
                Map.of("INPUT", 7L), 9));
        return verifyPassed(id);
    }

    @Test
    void thePermitLastsTheConfiguredLifetime() throws Exception {
        UUID attempt = verifiedBuild();
        permitLifetime.use(300);
        try {
            delivery.advance(attempt);
        } finally {
            permitLifetime.use(PublicationPermitLifetime.FLOOR_SECONDS);
        }

        assertLasts(300, attempt);
    }

    private void assertLasts(long seconds, UUID attempt) throws Exception {
        WorkPublicationPermit permit = permits.getFirst().permit();
        assertEquals(Duration.ofSeconds(seconds), Duration.between(permit.issuedAt(), permit.expiresAt()));
        assertEquals(1, count("SELECT count(*) FROM work_delivery_effect WHERE attempt_id=? AND permit_expires_at=?",
                attempt, Timestamp.from(permit.expiresAt())), "the stored expiry is the one the publisher checks");
    }

    /** Its publisher downloads and opens the build first, and the configured 30 seconds leave no time for that. */
    @Test
    void aBuildInABuildStoreGetsAtLeastFiveMinutes() throws Exception {
        UUID attempt = verifiedBuild();
        execute("UPDATE factory_run SET held_in='STORE',held_store_id='00000000-0000-0000-0000-000000000675' WHERE run_id=?",
                heldCommands.getLast().runId());

        delivery.advance(attempt);

        assertLasts(300, attempt);
    }

    @Test
    void aBuildOnTheDiskGetsTheConfiguredTime() throws Exception {
        UUID attempt = verifiedBuild();

        delivery.advance(attempt);

        assertLasts(PublicationPermitLifetime.FLOOR_SECONDS, attempt);
    }
}
