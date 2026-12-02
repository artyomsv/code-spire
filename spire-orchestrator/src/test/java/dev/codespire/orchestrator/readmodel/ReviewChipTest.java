package dev.codespire.orchestrator.readmodel;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** The chip rule, which the dashboard no longer has a copy of. */
class ReviewChipTest {

    /**
     * A status the rule does not know lands in Needs attention, so it is never hidden; but a status added on either
     * side must be placed on purpose, so the known set is held to the dashboard's {@code ReviewStatus} union.
     */
    @Test
    void theKnownStatusesAreTheDashboardsStatuses() throws IOException {
        assertEquals(new TreeSet<>(ReviewChip.KNOWN_STATUSES), dashboardStatuses());
    }

    @Test
    void everyKnownStatusIsInExactlyOneChip() {
        for (String status : ReviewChip.KNOWN_STATUSES) {
            assertNotNull(ReviewChip.of(status, false), status);
            assertNotNull(ReviewChip.of(status, true), status + ", degraded");
        }
    }

    @Test
    void waitingForChecksIsReviewing() {
        assertEquals(ReviewChip.REVIEWING, ReviewChip.of("waiting_for_checks", false));
    }

    /** It completed, so no other chip would surface it, and it leaves a decision: re-run, or raise the output cap. */
    @Test
    void aDegradedCompletedReviewNeedsAttention() {
        assertEquals(ReviewChip.NEEDS_ATTENTION, ReviewChip.of("completed", true));
        assertEquals(ReviewChip.COMPLETED, ReviewChip.of("completed", false));
    }

    /** The flag outlives the run that set it: a degraded review being re-reviewed is Reviewing, in one chip only. */
    @Test
    void theDegradedFlagCountsOnlyOnACompletedReview() {
        assertEquals(ReviewChip.REVIEWING, ReviewChip.of("reviewing", true));
        assertEquals(ReviewChip.CLOSED, ReviewChip.of("cancelled", true));
    }

    /** A refused review raises no attention row, so Needs attention is the only place it can be found. */
    @Test
    void aRefusedReviewNeedsAttention() {
        assertEquals(ReviewChip.NEEDS_ATTENTION, ReviewChip.of("refused", false));
        assertEquals(ReviewChip.NEEDS_ATTENTION, ReviewChip.of("failed", false));
    }

    /** A review skipped on red checks waits on the author, not the operator. */
    @Test
    void skippedIsClosed() {
        assertEquals(ReviewChip.CLOSED, ReviewChip.of("skipped", false));
    }

    /** Cancelled and superseded mean nothing is left to do, unlike a refusal. */
    @Test
    void cancelledAndSupersededAreClosed() {
        assertEquals(ReviewChip.CLOSED, ReviewChip.of("cancelled", false));
        assertEquals(ReviewChip.CLOSED, ReviewChip.of("superseded", false));
    }

    @Test
    void observedIsClosed() {
        assertEquals(ReviewChip.CLOSED, ReviewChip.of("observed", false));
    }

    @Test
    void anUnknownStatusNeedsAttention() {
        assertEquals(ReviewChip.NEEDS_ATTENTION, ReviewChip.of("CANARY-unknown", false));
    }

    @Test
    void aFilterNamesAChipByItsWireId() {
        assertEquals(Optional.of(ReviewChip.NEEDS_ATTENTION), ReviewChip.byId("failed"));
        assertEquals(Optional.empty(), ReviewChip.byId(ReviewChip.ALL));
        assertEquals(Optional.empty(), ReviewChip.byId("CANARY-nope"));
    }

    private static Set<String> dashboardStatuses() throws IOException {
        String api = Files.readString(repositoryRoot().resolve("spire-ui/src/api.ts"));
        int start = api.indexOf("export type ReviewStatus =");
        // Comments go before the cut: a comment in the union may hold a ';' or a quoted word.
        String rest = api.substring(start).replaceAll("//[^\\n]*", "");
        String union = rest.substring(0, rest.indexOf(';'));
        Set<String> statuses = new TreeSet<>();
        Matcher member = Pattern.compile("'([a-z_]+)'").matcher(union);
        while (member.find()) {
            statuses.add(member.group(1));
        }
        return statuses;
    }

    private static Path repositoryRoot() {
        Path candidate = Path.of("").toAbsolutePath();
        while (candidate != null && !Files.exists(candidate.resolve("spire-ui"))) {
            candidate = candidate.getParent();
        }
        return candidate;
    }
}
