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
    }

    @Test
    void aNewerRefusalOfTheSameBucketIsTheSameRow() {
        Instant reset = NOW.plusSeconds(300);

        assertEquals(limitedRows(new RefusalRow(MOLE, "core", NOW.minusSeconds(120), 5, reset)),
                limitedRows(new RefusalRow(MOLE, "core", NOW.minusSeconds(1), 5, reset)));
        assertEquals(limitedRows(new RefusalRow(MOLE, "unknown", NOW.minusSeconds(50), 60, null)),
                limitedRows(new RefusalRow(MOLE, "unknown", NOW.minusSeconds(1), 60, null)));
        assertEquals(limitedRows(new RefusalRow(MOLE, "unknown", NOW.minusSeconds(900), null, null)),
                limitedRows(new RefusalRow(MOLE, "unknown", NOW.minusSeconds(1), null, null)));
    }

    @Test
    void sourcesWithOneLabelAreToldApartInBothRows() {
        String otherHost = "unidentified|ghe.example.invalid";
        String oneHost = "unidentified|api.example.invalid";
        List<AttentionView> rows = new ForgeApiLimitAttentionRows.Stored(
                List.of(limit("core", 10, NOW.plusSeconds(600)),
                        new LimitRow("context|api.example.invalid|TEST-p", "core", 5000, 10, 4990, NOW.plusSeconds(600), NOW)),
                List.of(new RefusalRow(oneHost, "unknown", NOW, 60, null), new RefusalRow(otherHost, "unknown", NOW, 60, null)))
                .rows(new ForgeApiLimitAttentionRows.Mark(NOW, LOW_PERCENT),
                        source -> source.startsWith("unidentified") ? "Unidentified" : "TEST-mole");

        assertEquals(List.of("TEST-mole (scm, api.example.invalid, TEST-100) · REST",
                "TEST-mole (context, api.example.invalid, TEST-p) · REST",
                "Unidentified (unidentified, api.example.invalid) · secondary limit",
                "Unidentified (unidentified, ghe.example.invalid) · secondary limit"),
                rows.stream().map(AttentionView::subject).toList());
        assertEquals(4, rows.stream().map(row -> row.code() + row.subject() + row.action()).distinct().count());
    }

    @Test
    void nothingIsRaisedBeforeAnyBucketIsLowOrRefused() {
        ForgeApiLimitAttentionRows.Mark mark = new ForgeApiLimitAttentionRows.Mark(NOW, LOW_PERCENT);

        assertFalse(new ForgeApiLimitAttentionRows.Stored(List.of(limit("core", 4000, NOW.plusSeconds(600))),
                List.of(new RefusalRow(MOLE, "core", NOW.minusSeconds(600), 5, NOW.minusSeconds(60)))).raisesAny(mark));
        assertTrue(new ForgeApiLimitAttentionRows.Stored(List.of(limit("core", 10, NOW.plusSeconds(600))), List.of())
                .raisesAny(mark));
        assertTrue(new ForgeApiLimitAttentionRows.Stored(List.of(),
                List.of(new RefusalRow(MOLE, "core", NOW, 5, NOW.plusSeconds(60)))).raisesAny(mark));
    }

    @Test
    void aSecondaryLimitIsNamedAsOne() {
        AttentionView row = limitedRows(new RefusalRow(MOLE, "unknown", NOW.minusSeconds(30), 60, null)).getFirst();

        assertEquals("TEST-mole · secondary limit", row.subject());
        assertEquals("The forge refused a request of TEST-mole for a secondary limit. The forge named no reset time; "
                + "this warning goes when it stops refusing.", row.message());
        assertNull(row.since());
    }

    @Test
    void nothingStoredRaisesNothing() {
        assertTrue(rows(List.of(), List.of()).isEmpty());
    }
}
