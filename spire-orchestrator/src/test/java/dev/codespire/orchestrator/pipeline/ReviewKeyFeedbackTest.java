package dev.codespire.orchestrator.pipeline;

import com.github.tomakehurst.wiremock.WireMockServer;
import dev.codespire.orchestrator.factory.HarnessCredentialPool;
import dev.codespire.orchestrator.factory.HarnessCredentialPool.Selection;
import dev.codespire.orchestrator.factory.ProviderKeyChecks;
import dev.codespire.orchestrator.factory.TestPoolKeys;
import dev.codespire.orchestrator.llm.InMemoryKeyUse;
import dev.codespire.orchestrator.llm.LlmKeyValidator;
import dev.codespire.orchestrator.llm.ReviewKeyUse;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A round that failed to generate has its key tried against a stand-in vendor: only the vendor's 401 takes the
 * key out of the pool, and nothing that goes wrong reaches the consumer that asked. The check runs on the caller here,
 * except where the test is about the thread.
 */
@QuarkusTest
class ReviewKeyFeedbackTest {

    private static final String REVIEW_ID = "review::TEST-feedback/TEST-repo#1";
    private static final String SLOT = "TEST-commit";
    private static final String PROVIDER_NAME = "TEST-key-feedback";

    @Inject HarnessCredentialPool pool;
    @Inject ProviderKeyChecks keys;
    @Inject LlmKeyValidator validator;
    @Inject DataSource dataSource;

    private final InMemoryKeyUse keyUse = new InMemoryKeyUse();
    private final String label = "TEST-feedback-" + UUID.randomUUID();
    private WireMockServer vendor;
    private UUID provider;
    private UUID key;

    @BeforeEach
    void aRoundPaidWithAKeyOfTheStandIn() throws SQLException {
        vendor = new WireMockServer(options().dynamicPort());
        vendor.start();
        provider = UUID.randomUUID();
        execute("INSERT INTO llm_provider (id, name, type, base_url, enabled, is_default)"
                + " VALUES (?, ?, 'openai', ?, TRUE, FALSE)", provider, PROVIDER_NAME, vendor.baseUrl());
        key = TestPoolKeys.addTo(provider, label, "TEST-round-key");
        keyUse.record(REVIEW_ID, SLOT, key);
    }

    @AfterEach
    void removeOurs() throws SQLException {
        vendor.stop();
        execute("DELETE FROM harness_credential WHERE provider_id IN (SELECT id FROM llm_provider WHERE name = ?)",
                PROVIDER_NAME);
        execute("DELETE FROM llm_provider WHERE name = ?", PROVIDER_NAME);
    }

    @Test
    void aKeyTheVendorRefusesLeavesThePool() {
        vendorAnswers(401);

        feedback(keyUse).generateFailed(REVIEW_ID, SLOT);

        vendor.verify(getRequestedFor(urlEqualTo("/models")).withHeader("Authorization", equalTo("Bearer TEST-round-key")));
        assertEquals(new Selection.AllRejected(1), pool.selectForProvider(provider));
    }

    /** A 403 can be about this server's address or the key's rights to list models, so it is not proof of a dead key. */
    @Test
    void aForbiddenAnswerLeavesTheKeyInThePoolAndNamesItInTheLog() {
        vendorAnswers(403);
        List<String> logged = new ArrayList<>();

        whileLogging(logged, () -> feedback(keyUse).generateFailed(REVIEW_ID, SLOT));

        assertEquals(1, vendor.getAllServeEvents().size(), "it was asked");
        assertStillPays();
        assertEquals(1, logged.stream().filter(line -> line.contains("403") && line.contains(label)).count(),
                logged.toString());
        assertTrue(logged.stream().noneMatch(line -> line.contains("TEST-round-key")), logged.toString());
    }

    @Test
    void aVendorErrorLeavesTheKeyInThePool() {
        vendorAnswers(500);

        feedback(keyUse).generateFailed(REVIEW_ID, SLOT);

        assertEquals(1, vendor.getAllServeEvents().size(), "it was asked");
        assertStillPays();
    }

    @Test
    void anUnreachableVendorLeavesTheKeyInThePool() {
        vendor.stop();

        feedback(keyUse).generateFailed(REVIEW_ID, SLOT);

        assertStillPays();
    }

    /** The review failed for another reason. */
    @Test
    void aKeyTheVendorAcceptsStays() {
        vendorAnswers(200);

        feedback(keyUse).generateFailed(REVIEW_ID, SLOT);

        assertStillPays();
    }

    /**
     * A review starts at the vendor. During a gateway cutover the operator switches off the old key and edits the
     * provider's address. The review in flight fails, and nobody asked for a check, so the key goes nowhere.
     */
    @Test
    void aKeySwitchedOffDuringACutoverGetsNoProbe() {
        assertNoProbeAfter(gateway -> {
            pool.remove(key);
            TestPoolKeys.moveTo(provider, gateway);
        });
    }

    @Test
    void aSwitchedOffKeyGetsNoProbe() {
        assertNoProbeAfter(gateway -> pool.remove(key));
    }

    @Test
    void aKeyWhoseProviderMovedGetsNoProbe() {
        assertNoProbeAfter(gateway -> TestPoolKeys.moveTo(provider, gateway));
    }

    private void assertNoProbeAfter(Consumer<String> change) {
        WireMockServer gateway = new WireMockServer(options().dynamicPort());
        gateway.start();
        try {
            change.accept(gateway.baseUrl());

            feedback(keyUse).generateFailed(REVIEW_ID, SLOT);

            assertEquals(0, gateway.getAllServeEvents().size(), "the new address");
            assertEquals(0, vendor.getAllServeEvents().size(), "the old address");
        } finally {
            gateway.stop();
        }
    }

    @Test
    void aRoundWithNoRecordedKeyAsksNobody() {
        vendorAnswers(401);

        feedback(keyUse).generateFailed(REVIEW_ID, SLOT + "#run2");

        assertEquals(0, vendor.getAllServeEvents().size());
        assertStillPays();
    }

    @Test
    void aCheckThatFailsNeverReachesTheConsumer() {
        ReviewKeyFeedback feedback = feedback(new ReviewKeyUse() {
            @Override
            public Optional<UUID> keyOf(String reviewId, String slot) {
                throw new IllegalStateException("TEST-database-down");
            }
        });

        assertDoesNotThrow(() -> feedback.generateFailed(REVIEW_ID, SLOT));
    }

    @Test
    void aCheckThatCannotStartNeverReachesTheConsumer() {
        ReviewKeyFeedback feedback = feedback(keyUse);
        feedback.checks = task -> {
            throw new RejectedExecutionException("TEST-no-thread");
        };

        assertDoesNotThrow(() -> feedback.generateFailed(REVIEW_ID, SLOT));
    }

    /** The consumer is ordered per partition, so it must not wait for the vendor: the call returns before the check. */
    @Test
    void theCheckRunsOffTheCallersThread() throws Exception {
        CountDownLatch returned = new CountDownLatch(1);
        CompletableFuture<Thread> checkedOn = new CompletableFuture<>();
        ReviewKeyFeedback feedback = new ReviewKeyFeedback(); // the executor it is deployed with
        feedback.keyUse = new ReviewKeyUse() {
            @Override
            public Optional<UUID> keyOf(String reviewId, String slot) {
                awaitQuietly(returned);
                checkedOn.complete(Thread.currentThread());
                return Optional.empty();
            }
        };

        feedback.generateFailed(REVIEW_ID, SLOT);
        returned.countDown();

        assertNotSame(Thread.currentThread(), checkedOn.get(10, TimeUnit.SECONDS));
    }

    private static void whileLogging(List<String> into, Runnable work) {
        Handler capture = new Handler() {
            @Override
            public void publish(LogRecord line) {
                into.add(line.getMessage() + Arrays.toString(line.getParameters()) + line.getThrown());
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        Logger logger = Logger.getLogger(ReviewKeyFeedback.class.getName());
        logger.addHandler(capture);
        try {
            work.run();
        } finally {
            logger.removeHandler(capture);
        }
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private ReviewKeyFeedback feedback(ReviewKeyUse use) {
        ReviewKeyFeedback feedback = new ReviewKeyFeedback();
        feedback.keyUse = use;
        feedback.keys = keys;
        feedback.validator = validator;
        feedback.checks = Runnable::run;
        return feedback;
    }

    private void vendorAnswers(int status) {
        vendor.stubFor(get(urlEqualTo("/models")).willReturn(aResponse().withStatus(status)
                .withHeader("Content-Type", "application/json").withBody("{\"data\":[]}")));
    }

    private void assertStillPays() {
        assertEquals(key, assertInstanceOf(Selection.Chosen.class, pool.selectForProvider(provider)).member().id());
    }

    private void execute(String sql, Object... parameters) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) {
                ps.setObject(i + 1, parameters[i]);
            }
            ps.executeUpdate();
        }
    }
}
