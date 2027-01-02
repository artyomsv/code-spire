package dev.codespire.orchestrator.factory;

import dev.codespire.contract.command.HarnessImageCommand.Describe;
import dev.codespire.contract.event.HarnessImageResult.Described;
import dev.codespire.contract.event.HarnessImageResult.Status;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
class HarnessCatalogueRetriesTest {
    private static final HarnessImage OWN = new HarnessImage("codex", null);
    private static final HarnessImage JAVA = new HarnessImage("codex", "java");
    private static final HarnessImage ALIAS = new HarnessImage("codex", "jdk");
    private static final Instant ASKED = Instant.parse("2025-01-01T00:00:00Z");

    @Inject HarnessCatalogueStore store;
    @Inject DataSource dataSource;

    private final Map<HarnessImage, String> configured = new LinkedHashMap<>();
    private final List<Describe> sent = new ArrayList<>();
    private boolean offline;
    private final HarnessCatalogues service = new HarnessCatalogues() {
        @Override Map<HarnessImage, String> images() { return configured; }

        @Override void send(Describe command) {
            sent.add(command);
            if (offline) throw new IllegalStateException("broker unavailable");
        }
    };

    @BeforeEach
    void setup() {
        service.store = store;
        service.refreshEvery = "10m";
        configured.put(OWN, "own");
        configured.put(JAVA, "java:a");
    }

    @AfterEach
    void clean() throws SQLException {
        try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            statement.executeUpdate("DELETE FROM harness_catalogue");
        }
    }

    private void answer(String image, Status status, Instant asked) {
        service.record(new Described("test", OWN.harness(), image, status, List.of(), null, asked));
    }

    private Instant fail(Instant asked) {
        answer(configured.get(JAVA), Status.IMAGE_UNAVAILABLE, asked);
        return store.find(JAVA).orElseThrow().failedAt();
    }

    private void tick(Instant at) {
        service.clock = Clock.fixed(at, ZoneOffset.UTC);
        service.retryDue();
    }

    @Test
    void aliasesShareThreeClaimsAcrossFailuresAndRegularRefreshContinues() {
        configured.put(ALIAS, configured.get(JAVA));
        answer("own", Status.OK, ASKED);
        Instant failed = fail(ASKED);
        Instant latest = store.find(ALIAS).orElseThrow().failedAt();
        if (latest.isAfter(failed)) failed = latest;

        for (int attempt = 1; attempt <= 3; attempt++) {
            Instant due = failed.plusSeconds(60L * attempt);
            tick(due.minusSeconds(1));
            assertEquals(attempt - 1, sent.size());
            tick(due);
            tick(due);
            assertEquals(attempt, sent.size());
            Describe command = sent.getLast();
            assertEquals("java:a", command.image());
            assertEquals(OWN.harness(), command.harness());
            assertEquals(due, command.askedAt());
            fail(command.askedAt());
        }
        tick(failed.plusSeconds(600));
        assertEquals(3, sent.size());
        service.refresh();
        assertEquals(List.of("own", "java:a"), sent.subList(3, 5).stream().map(Describe::image).toList());
        fail(sent.getLast().askedAt());
        tick(failed.plusSeconds(1200));
        assertEquals(5, sent.size());
    }

    @ParameterizedTest
    @EnumSource(value = Status.class, names = {"OK", "NO_CATALOGUE", "UNREADABLE"})
    void authoritativeAnswerCancelsPendingWorkAndRestoresAllThreeAttempts(Status status) {
        Instant failed = fail(ASKED);
        tick(failed.plusSeconds(60));
        assertEquals(1, sent.size());
        answer("java:a", status, failed.plusSeconds(61));
        tick(failed.plusSeconds(180));
        assertEquals(1, sent.size());

        Instant next = fail(failed.plusSeconds(181));
        for (int attempt = 1; attempt <= 4; attempt++) tick(next.plusSeconds(60L * attempt));
        assertEquals(4, sent.size());
    }

    @Test
    void aNewFailureDefersAnAlreadyDueRetry() throws SQLException {
        fail(ASKED);
        try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            statement.executeUpdate("UPDATE harness_catalogue SET retry_due_at = now() - interval '1 minute'");
        }
        Instant latest = fail(ASKED.plusSeconds(1));
        tick(latest.plusSeconds(59));
        assertTrue(sent.isEmpty());
        tick(latest.plusSeconds(60));
        assertEquals(1, sent.size());
    }

    @Test
    void staleAnswersCannotChangeTheNextDeadlineOrRestoreAnAttempt() {
        Instant failed = fail(ASKED);
        Instant first = failed.plusSeconds(60);
        tick(first);
        fail(first);
        for (Instant asked : new Instant[] {ASKED, first, null}) {
            answer("java:a", Status.OK, asked);
            answer("java:a", Status.IMAGE_UNAVAILABLE, asked);
        }
        tick(first.plusSeconds(59));
        assertEquals(1, sent.size());
        tick(first.plusSeconds(60));
        assertEquals(2, sent.size());
        tick(first.plusSeconds(120));
        tick(first.plusSeconds(180));
        assertEquals(3, sent.size());
    }

    @Test
    void retiredReferencesAreSkippedAndDeliveryFailuresConsumeTheAllowance() {
        offline = true;
        Instant failed = fail(ASKED);
        for (int attempt = 1; attempt <= 4; attempt++) tick(failed.plusSeconds(60L * attempt));
        assertEquals(3, sent.size());
        configured.put(JAVA, "java:b");
        Instant replacement = fail(ASKED.plusSeconds(1));
        configured.remove(JAVA);
        tick(replacement.plusSeconds(60));
        configured.put(JAVA, "java:c");
        tick(replacement.plusSeconds(60));
        assertEquals(3, sent.size());
        configured.put(JAVA, "java:b");
        for (int attempt = 1; attempt <= 3; attempt++) tick(replacement.plusSeconds(60L * attempt));
        assertEquals(6, sent.size());
        assertEquals("java:b", sent.getLast().image());
    }

    @Test
    void overlappingTicksCanOnlyClaimOnce() throws Exception {
        Instant due = fail(ASKED).plusSeconds(60);
        var start = new CyclicBarrier(2);
        try (var threads = Executors.newFixedThreadPool(2)) {
            Callable<Boolean> tick = () -> {
                start.await();
                return store.claimRetry(List.of(JAVA.key()), "java:a", due);
            };
            var first = threads.submit(tick);
            var second = threads.submit(tick);
            assertNotEquals(first.get(), second.get());
        }
        assertFalse(store.claimRetry(List.of(JAVA.key()), "java:a", due.plusSeconds(59)));
    }

    @Test
    void offSkipsStartupRegularAndRetryWithoutClaiming() {
        Instant due = fail(ASKED).plusSeconds(60);
        service.refreshEvery = "off";
        service.onStart(null);
        service.refresh();
        tick(due);
        assertTrue(sent.isEmpty());
        service.refreshEvery = "10m";
        tick(due);
        assertEquals(1, sent.size());
        service.onStart(null);
        assertEquals(3, sent.size());
    }
}
