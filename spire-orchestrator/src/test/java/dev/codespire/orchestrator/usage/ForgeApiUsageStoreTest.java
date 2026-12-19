package dev.codespire.orchestrator.usage;

import dev.codespire.contract.usage.ForgeApiUsageReported;
import dev.codespire.contract.usage.ForgeApiUsageReported.Count;
import dev.codespire.contract.usage.ForgeApiUsageReported.Limit;
import dev.codespire.contract.usage.ForgeApiUsageReported.Refusal;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Against the real tables. Each test uses a source of its own, because the database is shared with every other test
 * of the module.
 */
@QuarkusTest
class ForgeApiUsageStoreTest {

    private static final String PULL = "/repos/{}/{}/pulls/{}";

    @Inject
    ForgeApiUsageStore store;

    @Inject
    ForgeApiUsageConsumer consumer;

    @Inject
    javax.sql.DataSource dataSource;

    /**
     * A refusal stored here is open for the bell (ForgeApiLimitAttentionRows), and other suites assert an empty bell
     * on this same database: the rows of this test's own source go when it ends.
     */
    @org.junit.jupiter.api.AfterEach
    void removeTheRowsOfThisSource() throws java.sql.SQLException {
        try (java.sql.Connection connection = dataSource.getConnection();
             java.sql.PreparedStatement limits = connection.prepareStatement("DELETE FROM forge_api_limit WHERE source = ?");
             java.sql.PreparedStatement refusals = connection.prepareStatement(
                     "DELETE FROM forge_api_refusal WHERE source = ?")) {
            limits.setString(1, source);
            limits.executeUpdate();
            refusals.setString(1, source);
            refusals.executeUpdate();
        }
    }

    private final Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
    private final String source = "scm|TEST-host|TEST-" + UUID.randomUUID();

    private ForgeApiUsageReported counts(String instance, Instant windowStart, Count... counts) {
        return new ForgeApiUsageReported(instance, windowStart, windowStart.plusSeconds(60), List.of(counts),
                List.of(), List.of());
    }

    private Count count(String template, long calls, long limited) {
        return new Count(source, "GET", template, "2xx", calls, limited);
    }

    private Limit core(long remaining, Instant observedAt) {
        return new Limit(source, "core", 5000, remaining, 5000 - remaining, now.plusSeconds(3600), observedAt);
    }

    private ForgeApiUsageReported limits(Limit... limits) {
        return new ForgeApiUsageReported("TEST-instance-a", now, now.plusSeconds(60), List.of(), List.of(limits),
                List.of());
    }

    private ForgeApiUsageReported refusals(Refusal... refusals) {
        return new ForgeApiUsageReported("TEST-instance-a", now, now.plusSeconds(60), List.of(), List.of(),
                List.of(refusals));
    }

    private List<ForgeApiUsageStore.UsageRow> usage(Instant from) {
        return store.usageSince(from).stream().filter(row -> row.source().equals(source)).toList();
    }

    private List<ForgeApiUsageStore.LimitRow> storedLimits() {
        return store.limits().stream().filter(row -> row.source().equals(source)).toList();
    }

    private List<ForgeApiUsageStore.RefusalRow> storedRefusals() {
        return store.refusals().stream().filter(row -> row.source().equals(source)).toList();
    }

    @Test
    void aWindowSentAgainWithMoreCallsKeepsTheLargerCountInAnyOrder() {
        store.store(counts("TEST-instance-a", now, count(PULL, 5, 1)));
        store.store(counts("TEST-instance-a", now, count(PULL, 3, 0)));

        assertEquals(5, usage(now.minusSeconds(60)).getFirst().calls());
        assertEquals(1, usage(now.minusSeconds(60)).getFirst().limitedCalls());
    }

    @Test
    void aMessageDeliveredTwiceCountsOnce() {
        ForgeApiUsageReported message = counts("TEST-instance-a", now, count(PULL, 3, 1));

        store.store(message);
        store.store(message);

        assertEquals(List.of(new ForgeApiUsageStore.UsageRow(source, "GET", PULL, 3, 1)),
                usage(now.minusSeconds(60)));
    }

    @Test
    void twoInstancesAndTwoWindowsAddUp() {
        store.store(counts("TEST-instance-a", now, count(PULL, 3, 0)));
        store.store(counts("TEST-instance-b", now, count(PULL, 4, 1)));
        store.store(counts("TEST-instance-a", now.plusSeconds(60), count(PULL, 5, 0)));

        assertEquals(List.of(new ForgeApiUsageStore.UsageRow(source, "GET", PULL, 12, 1)),
                usage(now.minusSeconds(60)));
    }

    @Test
    void aWindowBeforeThePeriodIsNotRead() {
        store.store(counts("TEST-instance-a", now.minus(25, ChronoUnit.HOURS), count(PULL, 3, 0)));

        assertTrue(usage(now.minus(24, ChronoUnit.HOURS)).isEmpty());
        assertEquals(1, usage(now.minus(7, ChronoUnit.DAYS)).size());
    }

    @Test
    void anOlderLimitNeverReplacesANewerOne() {
        store.store(limits(core(4000, now)));
        store.store(limits(core(4990, now.minusSeconds(30))));

        assertEquals(List.of(new ForgeApiUsageStore.LimitRow(source, "core", 5000, 4000, 1000,
                now.plusSeconds(3600), now)), storedLimits());
    }

    @Test
    void aNewerLimitReplacesAnOlderOne() {
        store.store(limits(core(4990, now.minusSeconds(30))));
        store.store(limits(core(4000, now)));

        assertEquals(4000, storedLimits().getFirst().remaining());
    }

    @Test
    void theLimitOfAnUnidentifiedSourceIsNeverKept() {
        String unidentified = "unidentified|TEST-" + UUID.randomUUID();
        store.store(new ForgeApiUsageReported("TEST-instance-a", now, now.plusSeconds(60), List.of(),
                List.of(new Limit(unidentified, "core", 5000, 4990, 10, now.plusSeconds(3600), now)), List.of()));

        assertTrue(store.limits().stream().noneMatch(row -> row.source().equals(unidentified)));
    }

    @Test
    void aMessageIsStoredWholeOrNotAtAll() {
        ForgeApiUsageReported broken = counts("TEST-instance-a", now, count(PULL, 3, 0),
                count("/repos/{}/{}/issues/{}", 2, 0), count("/user", -1, 0));

        assertThrows(IllegalStateException.class, () -> store.store(broken));

        assertTrue(usage(now.minusSeconds(60)).isEmpty());
    }

    @Test
    void limitsAreWrittenInKeyOrderWhateverOrderTheSenderSawThem() {
        Limit graphql = new Limit(source, "graphql", 5000, 4000, 1000, now.plusSeconds(3600), now);
        Limit other = new Limit("scm|TEST-host|TEST-0", "core", 5000, 4000, 1000, now.plusSeconds(3600), now);

        assertEquals(List.of(other, core(4000, now), graphql), ForgeApiUsageStore.inLockOrder(
                List.of(graphql, core(4000, now), other),
                java.util.Comparator.comparing(Limit::source).thenComparing(Limit::resource)));
    }

    @Test
    void theNewestRefusalOfABucketStaysWithItsNullableFields() {
        store.store(refusals(new Refusal(source, "unknown", now, 60, null)));
        store.store(refusals(new Refusal(source, "unknown", now.minusSeconds(30), null, null)));
        store.store(refusals(new Refusal(source, "core", now, null, now.plusSeconds(600))));

        List<ForgeApiUsageStore.RefusalRow> rows = storedRefusals();
        assertEquals(List.of(new ForgeApiUsageStore.RefusalRow(source, "core", now, null, now.plusSeconds(600)),
                new ForgeApiUsageStore.RefusalRow(source, "unknown", now, 60, null)), rows);
        assertNull(rows.getLast().resetAt());
    }

    @Test
    void theSweepDeletesOnlyWhatIsOlderThanTheCutoff() {
        store.store(counts("TEST-instance-a", now.minus(91, ChronoUnit.DAYS), count(PULL, 3, 0)));
        store.store(counts("TEST-instance-a", now.minus(1, ChronoUnit.DAYS), count(PULL, 4, 0)));

        store.deleteUsageBefore(now.minus(90, ChronoUnit.DAYS));

        assertEquals(List.of(new ForgeApiUsageStore.UsageRow(source, "GET", PULL, 4, 0)),
                usage(now.minus(200, ChronoUnit.DAYS)));
    }

    @Test
    void theConsumerIgnoresADroppedRecordAndAMessageThatCannotBeStored() {
        assertDoesNotThrow(() -> consumer.keep(null));
        assertDoesNotThrow(() -> consumer.keep(counts("TEST-instance-a", now, count("/user", -1, 0))));

        assertTrue(usage(now.minusSeconds(60)).isEmpty());
    }

    @Test
    void theConsumerStoresAMessage() {
        consumer.keep(counts("TEST-instance-a", now, count(PULL, 2, 0)));

        assertEquals(2, usage(now.minusSeconds(60)).getFirst().calls());
    }
}
