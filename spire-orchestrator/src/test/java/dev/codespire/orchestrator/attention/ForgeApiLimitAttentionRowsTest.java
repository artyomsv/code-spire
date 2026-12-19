package dev.codespire.orchestrator.attention;

import dev.codespire.contract.attention.AttentionView;
import dev.codespire.orchestrator.usage.ForgeApiUsageStore.LimitRow;
import dev.codespire.orchestrator.usage.ForgeApiUsageStore.RefusalRow;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The two rows are decided from stored rows and a time, with no database. */
class ForgeApiLimitAttentionRowsTest {

    private static final Instant NOW = Instant.parse("2026-12-19T10:00:00Z");
    private static final String MOLE = "scm|api.example.invalid|TEST-100";
    private static final int LOW_PERCENT = 10;

    private static LimitRow limit(String resource, long remaining, Instant resetAt) {
        return new LimitRow(MOLE, resource, 5000, remaining, 5000 - remaining, resetAt, NOW.minusSeconds(30));
    }

    private static List<AttentionView> rows(List<LimitRow> limits, List<RefusalRow> refusals) {
        return new ForgeApiLimitAttentionRows.Stored(limits, refusals)
                .rows(new ForgeApiLimitAttentionRows.Mark(NOW, LOW_PERCENT), source -> "TEST-mole");
    }

    private static List<AttentionView> lowRows(LimitRow... limits) {
        return rows(List.of(limits), List.of());
    }

    private static List<AttentionView> limitedRows(RefusalRow... refusals) {
        return rows(List.of(), List.of(refusals));
    }

    @Test
    void aBucketUnderTheMarkIsLowAndABucketOnTheMarkIsNot() {
        assertEquals(1, lowRows(limit("core", 499, NOW.plusSeconds(600))).size());
        assertTrue(lowRows(limit("core", 500, NOW.plusSeconds(600))).isEmpty());
    }

    @Test
    void aLowBucketPastItsResetRaisesNothing() {
        assertTrue(lowRows(limit("core", 10, NOW.minusSeconds(60))).isEmpty());
        assertTrue(lowRows(limit("core", 10, NOW)).isEmpty());
    }

    @Test
    void aLowRowNamesTheAccountTheBucketAndTheResetAndNoCount() {
        AttentionView row = lowRows(limit("core", 499, Instant.parse("2026-12-19T10:10:00Z"))).getFirst();

        assertEquals(ForgeApiLimitAttentionRows.LOW, row.code());
        assertEquals(AttentionView.Severity.WARNING, row.severity());
        assertEquals("TEST-mole · REST", row.subject());
        assertEquals("TEST-mole has less than 10% of its REST API requests left at its forge until "
                + "2026-12-19 10:10 UTC. Reviews on this account may be refused until then.", row.message());
        assertEquals("/", row.action());
        assertNull(row.dismiss());
        assertFalse(row.message().contains("499"), "a count would change the row with every request");
    }

    @Test
    void theSameLowBucketWithFewerRequestsLeftIsTheSameRow() {
        Instant reset = NOW.plusSeconds(600);

        assertEquals(lowRows(limit("core", 499, reset)), lowRows(limit("core", 3, reset)));
    }

    @Test
    void twoLowBucketsOfOneAccountAreTwoRows() {
        List<AttentionView> rows = lowRows(limit("core", 10, NOW.plusSeconds(600)),
                limit("graphql", 10, NOW.plusSeconds(600)));

        assertEquals(List.of("TEST-mole · REST", "TEST-mole · GraphQL"),
                rows.stream().map(AttentionView::subject).toList());
    }

    @Test
    void aRefusalIsOpenUntilItsResetTime() {
        assertEquals(1, limitedRows(new RefusalRow(MOLE, "core", NOW.minusSeconds(60), 5, NOW.plusSeconds(300))).size());
        assertTrue(limitedRows(new RefusalRow(MOLE, "core", NOW.minusSeconds(600), 5, NOW.minusSeconds(60))).isEmpty());
    }

    @Test
    void aRefusalWithNoResetIsOpenForItsRetryAfter() {
        assertEquals(1, limitedRows(new RefusalRow(MOLE, "unknown", NOW.minusSeconds(30), 60, null)).size());
        assertTrue(limitedRows(new RefusalRow(MOLE, "unknown", NOW.minusSeconds(61), 60, null)).isEmpty());
    }

    @Test
    void aRefusalThatNamedNoTimeIsOpenForOneHour() {
        assertEquals(1, limitedRows(new RefusalRow(MOLE, "unknown", NOW.minusSeconds(59 * 60), null, null)).size());
        assertTrue(limitedRows(new RefusalRow(MOLE, "unknown", NOW.minusSeconds(61 * 60), null, null)).isEmpty());
    }

    @Test
    void aRefusalRowNamesTheBucketAndWhenTheForgeTakesRequestsAgain() {
        AttentionView row = limitedRows(new RefusalRow(MOLE, "core", NOW.minusSeconds(60), null,
                Instant.parse("2026-12-19T10:05:00Z"))).getFirst();

        assertEquals(ForgeApiLimitAttentionRows.LIMITED, row.code());
        assertEquals("TEST-mole · REST", row.subject());
        assertEquals("The forge refused a request of TEST-mole for its REST API limit. It accepts requests again at "
                + "2026-12-19 10:05 UTC.", row.message());
        assertEquals(NOW.minusSeconds(60), row.since());
    }

    @Test
    void aSecondaryLimitIsNamedAsOne() {
        AttentionView row = limitedRows(new RefusalRow(MOLE, "unknown", NOW.minusSeconds(30), 60, null)).getFirst();

        assertEquals("TEST-mole · secondary limit", row.subject());
        assertTrue(row.message().contains("for a secondary limit."));
        assertTrue(row.message().endsWith("2026-12-19 10:00 UTC."));
    }

    @Test
    void nothingStoredRaisesNothing() {
        assertTrue(rows(List.of(), List.of()).isEmpty());
    }
}
