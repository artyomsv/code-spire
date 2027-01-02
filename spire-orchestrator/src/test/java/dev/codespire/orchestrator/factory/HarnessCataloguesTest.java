package dev.codespire.orchestrator.factory;

import dev.codespire.contract.event.HarnessImageResult;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The orchestrator's cache of which models each harness can run (M3.5 part M).
 *
 * <p>Model names are placeholders on purpose: this is about what the cache keeps and serves, and a list of
 * real names would go stale the day the vendor ships.
 */
@QuarkusTest
class HarnessCataloguesTest {

    @Inject HarnessCatalogues catalogues;
    @Inject FactoryConfig config;
    @Inject DataSource dataSource;

    private static final String HARNESS = "codex";

    @AfterEach
    void clean() throws SQLException {
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.executeUpdate("DELETE FROM harness_catalogue");
        }
    }

    @Inject ToolchainImages toolchains;

    private static final HarnessImage JAVA = new HarnessImage(HARNESS, "test-java");
    private static final String JAVA_IMAGE = "TEST-java-image";

    /** The toolchain image is another image with its own CLI: its list and its pin are kept beside the harness's own. */
    @Test
    void aToolchainImageAnswersForItselfAndNotForTheHarness() {
        catalogues.record(new HarnessImageResult.Described("TEST-own", HARNESS, image(),
                HarnessImageResult.Status.OK, List.of(model("TEST-own-model", true, 1)), "TEST-pin-own"));
        catalogues.record(new HarnessImageResult.Described("TEST-java", HARNESS, JAVA_IMAGE,
                HarnessImageResult.Status.OK, List.of(model("TEST-java-model", true, 1)), "TEST-pin-java"));

        assertEquals("TEST-pin-own", catalogues.get(HARNESS).orElseThrow().pinnedImage());
        assertEquals("TEST-pin-java", catalogues.admit(JAVA, "TEST-java-model", null).image());
        assertEquals("model_not_run_by_harness", catalogues.admit(JAVA, "TEST-own-model", null).refusal());
        assertEquals("TEST-pin-own", catalogues.admit(new HarnessImage(HARNESS, null), "TEST-own-model", null).image());
    }

    /** With no answer yet the build still runs in the image that was chosen, never in the harness's own. */
    @Test
    void aToolchainImageNobodyDescribedYetRunsAsConfigured() {
        assertEquals(JAVA_IMAGE, catalogues.admit(JAVA, "TEST-any", null).image());
        assertEquals("effort_unverifiable", catalogues.admit(JAVA, "TEST-any", "high").refusal());
    }

    @Test
    void aNameTheDeploymentDoesNotListIsRefusedAndNeverReplaced() {
        HarnessCatalogues.Admission refused = catalogues.admit(new HarnessImage(HARNESS, "test-gone"), "TEST-any", null);

        assertEquals("toolchain_unconfigured", refused.refusal());
        assertNull(refused.image());
        assertEquals(List.of("test-java"), toolchains.namesFor(HARNESS));
    }

    private String image() {
        return config.agentImage().get(HARNESS);
    }

    /**
     * The channel replays from its oldest record, so an answer can arrive after a newer one. The answer to
     * the NEWEST question is kept, whatever order they arrive in (review of PR #168).
     */
    @Test
    void anOlderAnswerArrivingLateDoesNotRollTheListBack() {
        java.time.Instant earlier = java.time.Instant.parse("2026-09-23T07:00:00Z");
        java.time.Instant later = earlier.plusSeconds(600);
        catalogues.record(new HarnessImageResult.Described("TEST-new", HARNESS, image(),
                HarnessImageResult.Status.OK, List.of(model("TEST-current", true, 1)), "TEST-pin-new", later));

        catalogues.record(new HarnessImageResult.Described("TEST-old", HARNESS, image(),
                HarnessImageResult.Status.OK, List.of(model("TEST-previous", true, 1)), "TEST-pin-old", earlier));
        // An answer from before times were sent is the oldest of all.
        catalogues.record(new HarnessImageResult.Described("TEST-untimed", HARNESS, image(),
                HarnessImageResult.Status.OK, List.of(model("TEST-untimed", true, 1)), "TEST-pin-untimed"));

        var kept = catalogues.get(HARNESS).orElseThrow();
        assertEquals("TEST-pin-new", kept.pinnedImage());
        assertTrue(kept.find("TEST-current").isPresent());
    }

    /** An answer with no time predates times: it may fill an empty cache, never replace a row. */
    @Test
    void anAnswerWithNoTimeReplacesNothing() {
        catalogues.record(new HarnessImageResult.Described("TEST-first", HARNESS, image(),
                HarnessImageResult.Status.OK, List.of(model("TEST-first", true, 1)), "TEST-pin-first"));

        catalogues.record(new HarnessImageResult.Described("TEST-second", HARNESS, image(),
                HarnessImageResult.Status.OK, List.of(model("TEST-second", true, 1)), "TEST-pin-second"));

        assertEquals("TEST-pin-first", catalogues.get(HARNESS).orElseThrow().pinnedImage());
    }

    @Test
    void aNewerAnswerReplacesAnOlderOne() {
        java.time.Instant earlier = java.time.Instant.parse("2026-09-23T07:00:00Z");
        catalogues.record(new HarnessImageResult.Described("TEST-old", HARNESS, image(),
                HarnessImageResult.Status.OK, List.of(model("TEST-previous", true, 1)), "TEST-pin-old", earlier));

        catalogues.record(new HarnessImageResult.Described("TEST-new", HARNESS, image(),
                HarnessImageResult.Status.OK, List.of(model("TEST-current", true, 1)), "TEST-pin-new",
                earlier.plusSeconds(600)));

        assertEquals("TEST-pin-new", catalogues.get(HARNESS).orElseThrow().pinnedImage());
    }

    /**
     * A run uses the exact image the list was read from; with nothing read, the tag, as before part M.
     * And an answer about an image the harness has since left pins nothing (review of PR #167).
     */
    @Test
    void aRunUsesTheImageTheListWasReadFromAndTheTagWhenNothingWasRead() {
        assertEquals(image(), catalogues.imageFor(HARNESS), "nothing read yet: the tag");

        catalogues.record(new HarnessImageResult.Described("TEST-request", HARNESS, image(),
                HarnessImageResult.Status.OK, List.of(model("TEST-model", true, 1)), "TEST-registry.invalid/agent@sha256:0000000000000000000000000000000000000000000000000000000000000000"));
        assertEquals("TEST-registry.invalid/agent@sha256:0000000000000000000000000000000000000000000000000000000000000000", catalogues.imageFor(HARNESS));
        assertEquals("TEST-registry.invalid/agent@sha256:0000000000000000000000000000000000000000000000000000000000000000", catalogues.admit(HARNESS, "TEST-model", null).image());

        catalogues.record(new HarnessImageResult.Described("TEST-request-2", HARNESS, "TEST-another-image:1",
                HarnessImageResult.Status.OK, List.of(model("TEST-model", true, 1)), "TEST-another@sha256:" + "1".repeat(64)));
        assertEquals("TEST-registry.invalid/agent@sha256:0000000000000000000000000000000000000000000000000000000000000000", catalogues.imageFor(HARNESS), "an answer about another image changes nothing");
    }

    private static HarnessImageResult.Model model(String slug, boolean visible, int priority) {
        return new HarnessImageResult.Model(slug, slug, "medium", List.of("low", "medium", "high"), visible, priority);
    }

    private HarnessImageResult.Described answer(String image, HarnessImageResult.Status status,
                                                List<HarnessImageResult.Model> models) {
        // Timed, as every answer is now: an untimed one predates times and replaces nothing.
        return new HarnessImageResult.Described("TEST-request", HARNESS, image, status, models, null,
                java.time.Instant.now());
    }

    /** "Not asked yet" and "the image declares nothing" send an operator to different places. */
    @Test
    void nothingHeardYetIsAbsentRatherThanAnEmptyList() {
        assertTrue(catalogues.get(HARNESS).isEmpty());
    }

    @Test
    void anAnswerIsKeptAndServed() {
        catalogues.record(answer(image(), HarnessImageResult.Status.OK,
                List.of(model("TEST-a", true, 2), model("TEST-b", true, 1))));

        var catalogue = catalogues.get(HARNESS).orElseThrow();
        assertEquals(HarnessImageResult.Status.OK, catalogue.status());
        assertEquals(2, catalogue.models().size());
    }

    /** Offered means the vendor's shown ones, in the vendor's own order — not insertion order. */
    @Test
    void theOfferedListIsTheVendorsShownModelsInTheVendorsOrder() {
        catalogues.record(answer(image(), HarnessImageResult.Status.OK, List.of(
                model("TEST-third", true, 30), model("TEST-hidden", false, 1), model("TEST-first", true, 10))));

        var offered = catalogues.get(HARNESS).orElseThrow().offered();

        assertEquals(List.of("TEST-first", "TEST-third"), offered.stream().map(HarnessImageResult.Model::slug).toList());
    }

    /** A hidden model is not OFFERED, but it still runs if named — so it must still be findable. */
    @Test
    void aHiddenModelIsNotOfferedButIsStillKnown() {
        catalogues.record(answer(image(), HarnessImageResult.Status.OK, List.of(model("TEST-hidden", false, 1))));

        var catalogue = catalogues.get(HARNESS).orElseThrow();
        assertTrue(catalogue.offered().isEmpty());
        assertTrue(catalogue.find("TEST-hidden").isPresent());
    }

    /**
     * An answer about an image the harness no longer runs is dropped.
     *
     * <p>A different tag of the same repository may carry a different CLI and a different list. Keeping an
     * answer that arrived after the configuration moved on would offer models that will not run.
     */
    @Test
    void anAnswerAboutAnotherImageIsNotKept() {
        catalogues.record(answer("TEST-some-other-image:tag", HarnessImageResult.Status.OK,
                List.of(model("TEST-stale", true, 1))));

        assertTrue(catalogues.get(HARNESS).isEmpty());
    }

    /** And the empty cases keep their reason, which is the whole point of storing a status. */
    @Test
    void anImageWithNoCatalogueSaysSoRatherThanLookingEmpty() {
        catalogues.record(answer(image(), HarnessImageResult.Status.NO_CATALOGUE, List.of()));

        var catalogue = catalogues.get(HARNESS).orElseThrow();
        assertEquals(HarnessImageResult.Status.NO_CATALOGUE, catalogue.status());
        assertTrue(catalogue.models().isEmpty());
    }

    /** A newer answer replaces the older one whole, including a change of status. */
    @Test
    void aNewerAnswerReplacesTheOlderOne() {
        catalogues.record(answer(image(), HarnessImageResult.Status.OK, List.of(model("TEST-old", true, 1))));
        catalogues.record(answer(image(), HarnessImageResult.Status.UNREADABLE, List.of()));

        var catalogue = catalogues.get(HARNESS).orElseThrow();
        assertEquals(HarnessImageResult.Status.UNREADABLE, catalogue.status());
        assertTrue(catalogue.find("TEST-old").isEmpty(), "nothing of the old list may survive a replacement");
    }

    private static final Instant ASKED = Instant.parse("2025-01-01T00:00:00Z");
    private static final Instant OBSERVED = ASKED.plusSeconds(1);
    private static final Instant FAILED = ASKED.plusSeconds(11);

    private HarnessImageResult.Described success(String name, Instant asked) {
        return new HarnessImageResult.Described("TEST-" + name, HARNESS, image(), HarnessImageResult.Status.OK,
                List.of(model(name, true, 2), model(name + "-hidden", false, 1)), "TEST-pin-" + name, asked);
    }

    private HarnessImageResult.Described outage(Instant asked) {
        return new HarnessImageResult.Described("TEST-outage", HARNESS, image(),
                HarnessImageResult.Status.IMAGE_UNAVAILABLE, List.of(), null, asked);
    }

    @Test
    void retainedModelsAndLevelsRunOnTheVerifiedPin() {
        var verified = success("TEST-current", ASKED);
        catalogues.record(verified);
        catalogues.record(outage(ASKED.plusSeconds(10)));

        var retained = catalogues.get(HARNESS).orElseThrow();
        assertNotNull(retained.failedAt());
        assertEquals(List.of(verified.models().getFirst()), retained.offered());
        assertTrue(retained.find("TEST-current-hidden").isPresent());
        var admitted = new HarnessCatalogues.Admission(null, verified.pinnedImage());
        assertEquals(admitted, catalogues.admit(HARNESS, "TEST-current", "high"));
        assertEquals(admitted, catalogues.admit(HARNESS, "TEST-current", null));
        assertEquals(admitted, catalogues.admit(HARNESS, "TEST-current-hidden", "low"));
        assertEquals(verified.pinnedImage(), catalogues.imageFor(HARNESS));
        assertEquals("model_not_run_by_harness", catalogues.refusal(HARNESS, "TEST-other", "high").orElseThrow());
        assertEquals("effort_not_offered", catalogues.refusal(HARNESS, "TEST-current", "max").orElseThrow());
    }

    @Test
    void aFirstFailureLeavesOnlyTheConfiguredTagAndCannotVerifyALevel() {
        catalogues.record(outage(ASKED));

        var failed = catalogues.get(HARNESS).orElseThrow();
        assertNotNull(failed.failedAt());
        assertEquals(new HarnessCatalogues.Catalogue(HARNESS, image(), HarnessImageResult.Status.IMAGE_UNAVAILABLE,
                List.of(), null, null, failed.failedAt()), failed);
        assertEquals("effort_unverifiable", catalogues.refusal(HARNESS, "TEST-any", "high").orElseThrow());
        assertEquals(new HarnessCatalogues.Admission(null, image()), catalogues.admit(HARNESS, "TEST-any", null));
        assertEquals(image(), catalogues.imageFor(HARNESS));
    }

    // Seed receipt times well apart from the database clock so even a fast replay is observable.
    private void seedTimes(Instant observed, Instant failed) throws SQLException {
        try (Connection c = dataSource.getConnection(); var ps = c.prepareStatement(
                "UPDATE harness_catalogue SET observed_at=?, failed_at=? WHERE harness=?")) {
            ps.setTimestamp(1, java.sql.Timestamp.from(observed));
            ps.setTimestamp(2, failed == null ? null : java.sql.Timestamp.from(failed));
            ps.setString(3, HARNESS);
            assertEquals(1, ps.executeUpdate());
        }
    }

    private void assertAskedAt(Instant expected) throws SQLException {
        try (Connection c = dataSource.getConnection(); var ps = c.prepareStatement(
                "SELECT asked_at FROM harness_catalogue WHERE harness=?")) {
            ps.setString(1, HARNESS);
            try (var rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals(expected, rs.getTimestamp(1).toInstant());
            }
        }
    }

    @Test
    void failuresAdvanceTheRequestTimeWithoutChangingTheVerifiedObservation() throws SQLException {
        var original = success("TEST-original", ASKED);
        catalogues.record(original);
        seedTimes(OBSERVED, null);
        for (int seconds : List.of(10, 20)) {
            Instant asked = ASKED.plusSeconds(seconds);
            catalogues.record(outage(asked));
            var kept = catalogues.get(HARNESS).orElseThrow();
            assertTrue(kept.failedAt().isAfter(FAILED));
            assertEquals(new HarnessCatalogues.Catalogue(HARNESS, image(), HarnessImageResult.Status.OK,
                    original.models(), OBSERVED, original.pinnedImage(), kept.failedAt()), kept);
            assertAskedAt(asked);
            if (seconds == 10) seedTimes(OBSERVED, FAILED);
        }
    }

    @Test
    void onlyANewerAnswerCanChangeTheFailureOrRecoverTheList() throws SQLException {
        catalogues.record(success("TEST-original", ASKED));
        Instant latest = ASKED.plusSeconds(10);
        var failure = outage(latest);
        catalogues.record(failure);
        seedTimes(OBSERVED, FAILED);
        var retained = catalogues.get(HARNESS).orElseThrow();
        for (var replay : List.of(success("TEST-late", ASKED.plusSeconds(5)), outage(ASKED.plusSeconds(6)),
                failure, success("TEST-equal", latest), outage(null), success("TEST-legacy", null))) {
            catalogues.record(replay);
            assertEquals(retained, catalogues.get(HARNESS).orElseThrow());
            assertAskedAt(latest);
        }

        var recovery = success("TEST-recovered", ASKED.plusSeconds(30));
        catalogues.record(recovery);
        var recovered = catalogues.get(HARNESS).orElseThrow();
        assertTrue(recovered.observedAt().isAfter(FAILED));
        assertEquals(new HarnessCatalogues.Catalogue(HARNESS, image(), HarnessImageResult.Status.OK,
                recovery.models(), recovered.observedAt(), recovery.pinnedImage(), null), recovered);
        catalogues.record(outage(ASKED.plusSeconds(20)));
        assertEquals(recovered, catalogues.get(HARNESS).orElseThrow());
        assertAskedAt(recovery.askedAt());
    }

    @ParameterizedTest
    @EnumSource(value = HarnessImageResult.Status.class, names = {"NO_CATALOGUE", "UNREADABLE"})
    void anAuthoritativeEmptyAnswerDiscardsTheListAndClearsTheFailure(HarnessImageResult.Status status)
            throws SQLException {
        catalogues.record(success("TEST-original", ASKED));
        catalogues.record(outage(ASKED.plusSeconds(10)));
        seedTimes(OBSERVED, FAILED);
        catalogues.record(new HarnessImageResult.Described("TEST-empty", HARNESS, image(), status,
                List.of(), "TEST-pin-empty", ASKED.plusSeconds(20)));
        var empty = catalogues.get(HARNESS).orElseThrow();
        assertTrue(empty.observedAt().isAfter(FAILED));
        assertEquals(new HarnessCatalogues.Catalogue(HARNESS, image(), status, List.of(),
                empty.observedAt(), "TEST-pin-empty", null), empty);

        catalogues.record(outage(ASKED.plusSeconds(30)));
        var unavailable = catalogues.get(HARNESS).orElseThrow();
        assertNotNull(unavailable.failedAt());
        assertEquals(new HarnessCatalogues.Catalogue(HARNESS, image(), HarnessImageResult.Status.IMAGE_UNAVAILABLE,
                List.of(), null, null, unavailable.failedAt()), unavailable);
        assertAskedAt(ASKED.plusSeconds(30));
    }

    @Test
    void aTimedFailureReplacesEvenANewerRowForAStaleReference() throws SQLException {
        catalogues.record(success("TEST-old", ASKED.plusSeconds(10)));
        try (Connection c = dataSource.getConnection(); var ps = c.prepareStatement(
                "UPDATE harness_catalogue SET image='TEST-old:tag' WHERE harness=?")) {
            ps.setString(1, HARNESS);
            assertEquals(1, ps.executeUpdate());
        }
        assertTrue(catalogues.get(HARNESS).isEmpty());
        catalogues.record(outage(ASKED));
        var failed = catalogues.get(HARNESS).orElseThrow();
        assertNotNull(failed.failedAt());
        assertEquals(new HarnessCatalogues.Catalogue(HARNESS, image(), HarnessImageResult.Status.IMAGE_UNAVAILABLE,
                List.of(), null, null, failed.failedAt()), failed);
        assertAskedAt(ASKED);
    }

    @Test
    void aTimedReadReplacesAnUntimedFirstFailure() throws SQLException {
        catalogues.record(outage(null));
        var failed = catalogues.get(HARNESS).orElseThrow();
        assertNull(failed.observedAt());
        assertNotNull(failed.failedAt());
        var success = success("TEST-current", ASKED);
        catalogues.record(success);
        var current = catalogues.get(HARNESS).orElseThrow();
        assertNotNull(current.observedAt());
        assertNull(current.failedAt());
        assertEquals(success.pinnedImage(), current.pinnedImage());
        assertAskedAt(ASKED);
    }
}
