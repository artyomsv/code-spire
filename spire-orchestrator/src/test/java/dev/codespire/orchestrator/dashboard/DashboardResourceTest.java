package dev.codespire.orchestrator.dashboard;

import dev.codespire.contract.review.TokenType;
import dev.codespire.orchestrator.llm.AgentCallSlots;
import dev.codespire.orchestrator.llm.CallRefs;
import dev.codespire.orchestrator.llm.ChargeCall;
import dev.codespire.orchestrator.llm.ChargeKind;
import dev.codespire.orchestrator.llm.ChargeLine;
import dev.codespire.orchestrator.llm.ReviewSpend;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.path.json.JsonPath;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The dashboard read, scoped to a repository only this test writes: the module shares one database, so every
 * figure that is asserted exactly is asserted inside that scope, and every row is removed afterwards.
 */
@QuarkusTest
class DashboardResourceTest {

    private static final String PROVIDER = "github";
    private static final String SEED_ORIGIN = "https://test-dash.invalid";
    private String seedRepository;
    private static final String SLUG = "app";
    private static final String MODEL = "TEST-DASH-MODEL";
    private static final long RATE = 1_000_000L;

    @Inject
    ReviewProjection projection;

    @Inject
    DataSource dataSource;

    private final String workspace = "TEST-dash-" + UUID.randomUUID().toString().substring(0, 8);
    private final String runId = "TEST-dash-run-" + UUID.randomUUID();
    private String seat;

    @BeforeEach
    void seed() {
        seat = seat();
        seedRepository = UUID.randomUUID().toString();
        update("INSERT INTO repository (id, scm_type, forge_origin, workspace, slug)"
                + " VALUES (CAST(? AS uuid), ?, ?, ?, ?)", seedRepository, PROVIDER, SEED_ORIGIN, workspace, SLUG);
        review(1, "author-one");
        review(2, "author-two");
        // Review 1: a first round and a re-review, two rounds.
        charge(1, CallRefs.reviewSlot("c1", 1), ChargeKind.REVIEW, null,
                ChargeLine.metered(TokenType.INPUT, 1_000, RATE));
        charge(1, CallRefs.reviewSlot("c1", 2), ChargeKind.RECONCILE, null,
                ChargeLine.metered(TokenType.OUTPUT, 500, RATE));
        // Review 2: one round of two agents on a seat. The agents are one round, not two.
        charge(2, AgentCallSlots.of("c9", 1, "security"), ChargeKind.REVIEW, seat,
                ChargeLine.seat(TokenType.INPUT, 2_000, 7L));
        charge(2, AgentCallSlots.of("c9", 1, "style"), ChargeKind.REVIEW, seat,
                ChargeLine.seat(TokenType.CACHED_INPUT, 3_000, 5L));
        finding(1, "src/a.ts", "BLOCKER", "RESOLVED");
        finding(1, "src/a.ts", "MINOR", null);
        finding(2, "src/b.ts", "NIT", "ACKNOWLEDGED");
        finding(2, "src/b.ts", "MAJOR", "SUPERSEDED");
        // A re-review that could not inspect the file keeps its finding open.
        finding(1, "src/c.ts", "MINOR", "UNCHANGED");
        // Raised again at a posted finding's anchor in round 2: the thread stays on round 1's row, so this one has
        // none. Not posted, never open, or it would outlive the review closing the finding.
        update("INSERT INTO review_finding (review_id, round, path, start_line, end_line, severity)"
                + " VALUES (?, 2, 'src/a.ts', 1, 1, 'MINOR')", reviewId(1));
        // A learned preference hid this one: raised, never open.
        update("INSERT INTO review_finding (review_id, round, path, start_line, end_line, severity, suppressed_by)"
                + " VALUES (?, 1, 'src/d.ts', 1, 1, 'MAJOR', ?)", reviewId(1), preference());
        // A factory build in the same repository: its tokens and money count, it adds no review round, and its
        // second call came back with no price.
        run();
        runCharge("run:" + runId + ":agent:1", "METERED", 100L);
        runCharge("run:" + runId + ":agent:2", "UNKNOWN", null);
        // Every charge on one known day, so the calendar measures rounds and not the clock crossing midnight.
        exec("UPDATE llm_charge SET priced_at = date_trunc('day', now()) - interval '1 day' + interval '12 hours'"
                + " WHERE subject_id LIKE 'review::" + workspace + "/%' OR subject_id = '" + runId + "'");
    }

    @AfterEach
    void clean() {
        exec("DELETE FROM llm_charge WHERE subject_id LIKE 'review::" + workspace + "/%'"
                + " OR subject_id = '" + runId + "'");
        exec("DELETE FROM llm_charge WHERE subject_id = '" + runId + "-reg'");
        exec("DELETE FROM factory_run WHERE run_id IN ('" + runId + "', '" + runId + "-reg')");
        exec("DELETE FROM review_finding WHERE review_id LIKE 'review::" + workspace + "/%'");
        exec("DELETE FROM learned_preference WHERE scope_value = '" + workspace + "'");
        exec("DELETE FROM review_status WHERE workspace LIKE '" + workspace + "%'");
        exec("DELETE FROM repository WHERE workspace LIKE '" + workspace + "%'");
        exec("DELETE FROM harness_credential WHERE id = '" + seat + "'");
    }

    @Test
    @TestSecurity(user = "TEST-OPERATOR", roles = "spire-admin")
    void aRepositoryCountsItsReviewsRoundsTokensAndMoney() {
        JsonPath body = scoped("7d");

        assertEquals(2, body.getInt("totals.reviews"));
        assertEquals(3, body.getInt("totals.rounds"), "a re-review is a round; two agents of one run are one");
        assertEquals(6_610, body.getLong("totals.tokens"), "the factory run's tokens count");
        assertEquals(1_600, body.getLong("totals.apiMillicents"), "only the API calls are spend, the run's included");
        assertEquals(1, body.getInt("totals.unpricedApiCalls"), "a call with no price is counted, never a zero");
        assertEquals(12, body.getLong("totals.listMillicents"), "a seat's API price is kept apart");
        assertEquals(2, body.getInt("totals.seatCalls"));
        assertEquals(List.of(1, 2), body.getList("roundsPerReview", Integer.class).stream().sorted().toList());
    }

    @Test
    @TestSecurity(user = "TEST-OPERATOR", roles = "spire-admin")
    void aRepositoryListsItsModelsPayersAuthorsAndPullRequests() {
        JsonPath body = scoped("7d");

        assertEquals(List.of(MODEL), body.getList("models.model"));
        assertEquals(6_610, body.getLong("models[0].tokens"));
        assertEquals(1, body.getInt("models[0].unpriced"));
        assertTrue(body.getList("credentials.kind").contains("seat"), "the seat is named as a seat");
        assertTrue(body.getList("credentials.label").contains("TEST-dash-seat-" + seat));
        assertTrue(body.getList("credentials.ref").contains(seat), "a payer is its pool member, not its label");
        assertEquals(List.of("author-one", "author-two"), body.getList("authors.author", String.class).stream()
                .sorted().toList());
        assertEquals(2, body.getList("pullRequests").size());
        assertEquals(1, body.getList("calendar.days").size(), "every round fell on one pinned day");
        assertEquals(3, body.getInt("calendar.days[0].rounds"));
    }

    @Test
    @TestSecurity(user = "TEST-OPERATOR", roles = "spire-admin")
    void findingsAreCountedBySeverityAndFile() {
        JsonPath body = scoped("7d");

        assertEquals(1, body.getInt("severities.find { it.severity == 'BLOCKER' }.resolved"));
        assertEquals(1, body.getInt("severities.find { it.severity == 'NIT' }.dismissed"));
        assertEquals(1, body.getInt("severities.find { it.severity == 'MAJOR' }.superseded"), "superseded is closed");
        assertEquals(0, body.getInt("severities.find { it.severity == 'MAJOR' }.open"), "a hidden finding is not open");
        assertEquals(1, body.getInt("severities.find { it.severity == 'MAJOR' }.suppressed"));
        assertEquals(2, body.getInt("severities.find { it.severity == 'MAJOR' }.raised"));
        assertEquals(2, body.getInt("severities.find { it.severity == 'MINOR' }.open"), "UNCHANGED stays open");
        assertEquals(1, body.getInt("severities.find { it.severity == 'MINOR' }.unposted"), "a repeat is not open");
        assertEquals(3, body.getInt("severities.find { it.severity == 'MINOR' }.raised"));
        assertEquals(SLUG, body.getString("files[0].slug"), "a file is named with its repository");
        assertEquals("src/a.ts", body.getString("files[0].path"));
        assertEquals(1, body.getInt("files[0].blockerOrMajor"));
        assertEquals(1, body.getInt("files[0].minor"), "the repeat at a posted finding's anchor is not a second one");
    }

    @Test
    @TestSecurity(user = "TEST-OPERATOR", roles = "spire-admin")
    void theWholeDeploymentListsTheRepositoryAndNoPullRequests() {
        JsonPath body = given().get("/api/dashboard?period=7d").then().statusCode(200).extract().jsonPath();

        assertTrue(body.getList("repositories.workspace").contains(workspace));
        assertEquals(0, body.getList("pullRequests").size(), "pull requests are listed for one repository only");
        assertEquals("DAY", body.getString("period.bucket"));
    }

    @Test
    @TestSecurity(user = "TEST-OPERATOR", roles = "spire-admin")
    void twoForgesWithTheSameRepositoryNameAreTwoRepositories() {
        String first = registeredRepository("https://TEST-a.invalid", 3);
        String second = registeredRepository("https://TEST-b.invalid", 4);

        JsonPath both = given().get("/api/dashboard?period=7d").then().statusCode(200).extract().jsonPath();
        List<String> ids = both.getList("repositories.findAll { it.workspace == '" + registeredWorkspace()
                + "' }.repositoryId", String.class);
        assertEquals(List.of(first, second).stream().sorted().toList(), ids.stream().sorted().toList(),
                "one row per registration, not per name");

        // A run of the first registration that stored the repository's path split differently is still that row.
        update("INSERT INTO factory_run (run_id, provider_type, workspace, slug, subject, attempt, status, harness,"
                + " model, base_branch, base_commit, branch, repository_id) VALUES (?, ?, ?, ?, 'TEST-SUBJECT', 1,"
                + " 'queued', 'codex', ?, 'main', 'TESTSHA0', 'spire/TEST-SUBJECT', CAST(? AS uuid))",
                runId + "-reg", PROVIDER, registeredWorkspace() + "/TEST-split", "TEST-split-" + SLUG, MODEL, first);
        update("INSERT INTO llm_charge (id, subject_id, subject_kind, capability, call_ref, kind, model, pricing_mode,"
                + " token_type, tokens, rate_millicents_per_million, cost_millicents)"
                + " VALUES (gen_random_uuid(), ?, 'RUN', 'BUILD', ?, 'BUILD', ?, 'METERED', 'INPUT', 5, ?, 0)",
                runId + "-reg", "run:" + runId + "-reg:agent:1", MODEL, RATE);

        JsonPath all = given().get("/api/dashboard?period=7d").then().statusCode(200).extract().jsonPath();
        assertEquals(1, all.getList("repositories.findAll { it.repositoryId == '" + first + "' }").size(),
                "one row per registration, in the registry's name");

        JsonPath one = given().queryParam("period", "7d").queryParam("repository", first)
                .get("/api/dashboard").then().statusCode(200).extract().jsonPath();
        assertEquals(1, one.getInt("totals.reviews"), "the other forge's review is not counted");
        assertEquals(15, one.getLong("totals.tokens"), "the review's 10 and the split run's 5");
        assertEquals(first, one.getString("scope.repositoryId"));
        assertEquals("https://TEST-a.invalid", one.getString("scope.forgeOrigin"));
        assertEquals(SLUG, one.getString("scope.slug"), "an id is read back to the name it shows");
        given().get("/api/dashboard?repository=" + UUID.randomUUID()).then().statusCode(404);
        given().get("/api/dashboard?repository=TEST-not-a-uuid").then().statusCode(400)
                .body(not(containsString("TEST-not-a-uuid")));
        given().queryParam("repository", first).queryParam("provider", PROVIDER).queryParam("workspace", workspace)
                .queryParam("slug", SLUG).get("/api/dashboard").then().statusCode(400)
                .body(containsString("not both"));
    }

    @Test
    @TestSecurity(user = "TEST-OPERATOR", roles = "spire-admin")
    void twoUnregisteredForgesWithTheSameNameAreToldApartByTheirAddress() {
        String legacy = workspace + "-legacy";
        String path = "/" + legacy + "/" + SLUG + "/-/merge_requests/";
        legacyReview(5, legacy, "https://TEST-x.invalid" + path + "5", null);
        // The same forge in another spelling: host case and the default port do not make a second repository.
        legacyReview(8, legacy, "HTTPS://TEST-X.invalid:443" + path + "8", null);
        legacyReview(6, legacy, "https://TEST-y.invalid" + path + "6", null);
        legacyReview(11, legacy, "https://TEST-x.invalid:" + path + "11", null);
        // Credentials in the address: no origin, so they never reach the page or a link.
        legacyReview(9, legacy, "https://TEST-user:TEST-secret@TEST-z.invalid" + path + "9", null);

        JsonPath all = given().get("/api/dashboard?period=7d").then().statusCode(200).extract().jsonPath();
        List<String> origins = all.getList("repositories.findAll { it.workspace == '" + legacy + "' }.forgeOrigin",
                String.class);
        assertEquals(3, origins.size());
        assertTrue(origins.contains("https://test-x.invalid") && origins.contains("https://test-y.invalid")
                && origins.contains(null), String.valueOf(origins));
        assertFalse(all.prettify().contains("TEST-secret"), "credentials in an address never reach the response");
        JsonPath unknown = given().queryParam("period", "7d").queryParam("provider", PROVIDER)
                .queryParam("workspace", legacy).queryParam("slug", SLUG)
                .get("/api/dashboard").then().statusCode(200).extract().jsonPath();
        assertFalse(unknown.prettify().contains("TEST-secret"), "nor does the pull request table");

        JsonPath one = given().queryParam("period", "7d").queryParam("provider", PROVIDER)
                .queryParam("workspace", legacy).queryParam("slug", SLUG)
                .queryParam("origin", "https://TEST-X.invalid:0443")
                .get("/api/dashboard").then().statusCode(200).extract().jsonPath();
        assertEquals(3, one.getInt("totals.reviews"), "every spelling counts; the other forges' reviews do not");
    }

    @Test
    @TestSecurity(user = "TEST-OPERATOR", roles = "spire-admin")
    void anAddressByNameFollowsItsHistoryIntoARegistration() {
        String linked = workspace + "-linked";
        String id = UUID.randomUUID().toString();
        update("INSERT INTO repository (id, scm_type, forge_origin, workspace, slug)"
                + " VALUES (CAST(? AS uuid), ?, 'https://test-linked.invalid', ?, ?)", id, PROVIDER, linked, SLUG);
        legacyReview(7, linked, "https://TEST-linked.invalid/" + linked + "/" + SLUG + "/pull/7", id);

        JsonPath body = given().queryParam("period", "7d").queryParam("provider", PROVIDER)
                .queryParam("workspace", linked).queryParam("slug", SLUG)
                .get("/api/dashboard").then().statusCode(200).extract().jsonPath();
        assertEquals(id, body.getString("scope.repositoryId"), "the bridge moved every row; the name means it now");
        assertEquals(1, body.getInt("totals.reviews"));

        // Another forge's review of the same name, never linked, does not hold back this forge's address.
        legacyReview(12, linked, "https://TEST-other.invalid/" + linked + "/" + SLUG + "/pull/12", null);
        JsonPath qualified = given().queryParam("period", "7d").queryParam("provider", PROVIDER)
                .queryParam("workspace", linked).queryParam("slug", SLUG)
                .queryParam("origin", "https://test-linked.invalid")
                .get("/api/dashboard").then().statusCode(200).extract().jsonPath();
        assertEquals(id, qualified.getString("scope.repositoryId"));
    }

    @Test
    @TestSecurity(user = "TEST-OPERATOR", roles = "spire-admin")
    void aRepositoryWithAFindingButNoChargeInThePeriodIsListed() {
        String quiet = workspace + "-quiet";
        // A person's /finding today on a review whose paid calls fell outside the period: no charge, one finding.
        update("INSERT INTO review_status (review_id, workspace, slug, pr_id, author, provider_type, status, title,"
                + " html_url) VALUES (?, ?, ?, 14, 'TEST-author', ?, 'completed', 'TEST title', ?)",
                reviewId(14), quiet,
                SLUG, PROVIDER, "https://TEST-quiet.invalid/" + quiet + "/" + SLUG + "/pull/14");
        finding(14, "src/q.ts", "MAJOR", null);

        JsonPath all = given().get("/api/dashboard?period=24h").then().statusCode(200).extract().jsonPath();
        String row = "repositories.find { it.workspace == '" + quiet + "' }";
        assertEquals("https://test-quiet.invalid", all.getString(row + ".forgeOrigin"), "listed, so it can be picked");
        assertEquals(0, all.getLong(row + ".tokens"));
        assertEquals(0, all.getInt(row + ".reviews"));
    }

    @Test
    @TestSecurity(user = "TEST-OPERATOR", roles = "spire-admin")
    void aForgeWhoseHeaderNamesTheActorIsNotRanked() {
        String other = workspace + "-actor";
        update("INSERT INTO review_status (review_id, workspace, slug, pr_id, author, author_id, provider_type, status,"
                + " title, html_url) VALUES (?, ?, ?, 13, 'TEST-actor', 'TEST-id-actor', 'gitlab', 'completed',"
                + " 'TEST title', ?)", reviewId(13), other, SLUG,
                "https://TEST-actor.invalid/" + other + "/" + SLUG + "/-/merge_requests/13");
        charge(13, CallRefs.reviewSlot("c13", 1), ChargeKind.REVIEW, null,
                ChargeLine.metered(TokenType.INPUT, 10, RATE));

        JsonPath all = given().get("/api/dashboard?period=7d").then().statusCode(200).extract().jsonPath();
        List<String> authors = all.getList("authors.author", String.class);
        assertTrue(authors.contains("author-one"), String.valueOf(authors));
        assertFalse(authors.contains("TEST-actor"), "a GitLab header names who acted, not who opened the request");
    }

    @Test
    @TestSecurity(user = "TEST-OPERATOR", roles = "spire-admin")
    void aGitLabAddressSplitAnotherWayFollowsItsHistoryIntoARegistration() {
        String group = workspace + "-group";
        String id = UUID.randomUUID().toString();
        update("INSERT INTO repository (id, scm_type, forge_origin, workspace, slug)"
                + " VALUES (CAST(? AS uuid), ?, 'https://TEST-sub.invalid', ?, ?)",
                id, PROVIDER, group + "/TEST-sub", SLUG);
        // Saved before registration as group + sub/app; the registry splits the same path as group/sub + app.
        legacyReview(10, group, "https://TEST-sub.invalid/" + group + "/TEST-sub/" + SLUG + "/-/merge_requests/10", id);
        update("UPDATE review_status SET slug = ? WHERE review_id = ?", "TEST-sub/" + SLUG, reviewId(10));

        JsonPath body = given().queryParam("period", "7d").queryParam("provider", PROVIDER)
                .queryParam("workspace", group).queryParam("slug", "TEST-sub/" + SLUG)
                .get("/api/dashboard").then().statusCode(200).extract().jsonPath();
        assertEquals(id, body.getString("scope.repositoryId"));
        assertEquals(1, body.getInt("totals.reviews"));
    }

    @Test
    @TestSecurity(user = "TEST-VIEWER", roles = "spire-viewer")
    void aViewerCannotLearnARegistrationWithNoActivity() {
        String idle = bareRepository();

        given().get("/api/dashboard?repository=" + idle).then().statusCode(404)
                .body(not(containsString(registeredWorkspace())));
        // By its name too: read as given, exactly as for a repository that does not exist.
        JsonPath byName = given().queryParam("provider", PROVIDER).queryParam("workspace", registeredWorkspace())
                .queryParam("slug", SLUG).get("/api/dashboard").then().statusCode(200).extract().jsonPath();
        assertNull(byName.getString("scope.repositoryId"));
        assertEquals(0, byName.getInt("totals.reviews"));
    }

    @Test
    @TestSecurity(user = "TEST-OPERATOR", roles = "spire-admin")
    void anAdminMayNameARegistrationWithNoActivity() {
        String idle = bareRepository();

        JsonPath body = given().get("/api/dashboard?repository=" + idle).then().statusCode(200).extract().jsonPath();
        assertEquals(registeredWorkspace(), body.getString("scope.workspace"));
    }

    @Test
    @TestSecurity(user = "TEST-OPERATOR", roles = "spire-admin")
    void theLastDayIsReadByTheHour() {
        assertEquals("HOUR", scoped("24h").getString("period.bucket"));
    }

    @Test
    @TestSecurity(user = "TEST-OPERATOR", roles = "spire-admin")
    void anUnknownPeriodOrAHalfNamedRepositoryIsRefused() {
        given().get("/api/dashboard?period=TEST-pasted-secret").then().statusCode(400)
                .body(containsString("24h"), not(containsString("TEST-pasted-secret")));
        given().get("/api/dashboard?workspace=" + workspace).then().statusCode(400)
                .body(containsString("provider, workspace and slug"));
    }

    @Test
    @TestSecurity(user = "TEST-VIEWER", roles = "spire-viewer")
    void aViewerMayReadButNotTheAuthorRanking() {
        JsonPath body = scoped("7d");

        assertNull(body.get("authors"), "per-author activity is an admin's to read (ADR-027)");
        assertEquals(2, body.getInt("totals.reviews"));
    }

    @Test
    void anonymousIsRefused() {
        given().get("/api/dashboard").then().statusCode(401);
    }

    /** The seeded repository, registered: its reviews and its build are read by its id. */
    private JsonPath scoped(String period) {
        return given().queryParam("period", period).queryParam("repository", seedRepository)
                .get("/api/dashboard").then().statusCode(200).extract().jsonPath();
    }

    private String reviewId(int pr) {
        return "review::" + workspace + "/" + SLUG + "#" + pr;
    }

    private void charge(int pr, String slot, ChargeKind kind, String credentialRef, ChargeLine line) {
        String reviewId = reviewId(pr);
        ReviewSpend spend = new ReviewSpend(reviewId, CallRefs.of(reviewId, slot, kind), kind, credentialRef);
        projection.recordCharges(ChargeCall.forReview(spend, MODEL, List.of(line)));
    }

    private String registeredWorkspace() {
        return workspace + "-reg";
    }

    /** A charged review of {@code pr} in {@code ws}, with its address and, once linked, its registration. */
    private void legacyReview(int pr, String ws, String htmlUrl, String repositoryId) {
        update("INSERT INTO review_status (review_id, workspace, slug, pr_id, author, provider_type, status, title,"
                + " html_url, repository_id) VALUES (?, ?, ?, ?, 'TEST-author', ?, 'completed', 'TEST title', ?,"
                + " CAST(? AS uuid))", reviewId(pr), ws, SLUG, (long) pr, PROVIDER, htmlUrl, repositoryId);
        charge(pr, CallRefs.reviewSlot("c" + pr, 1), ChargeKind.REVIEW, null,
                ChargeLine.metered(TokenType.INPUT, 10, RATE));
    }

    /** An approved learned preference, scoped to this test's workspace so the cleanup finds it. */
    private long preference() {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "INSERT INTO learned_preference (scope_type, scope_value, category, path_glob, severity, state)"
                        + " VALUES ('repo', ?, 'TEST', 'TEST/**', 'MAJOR', 'APPROVED') RETURNING id")) {
            ps.setString(1, workspace);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("test SQL failed: learned_preference", e);
        }
    }

    /** A registered repository with no review or run. Returns its id. */
    private String bareRepository() {
        String id = UUID.randomUUID().toString();
        update("INSERT INTO repository (id, scm_type, forge_origin, workspace, slug)"
                + " VALUES (CAST(? AS uuid), ?, 'https://TEST-idle.invalid', ?, ?)",
                id, PROVIDER, registeredWorkspace(), SLUG);
        return id;
    }

    /** A registered repository on {@code origin}, with one charged review. Returns the repository id. */
    private String registeredRepository(String origin, int pr) {
        String id = UUID.randomUUID().toString();
        update("INSERT INTO repository (id, scm_type, forge_origin, workspace, slug)"
                + " VALUES (CAST(? AS uuid), ?, ?, ?, ?)",
                id, PROVIDER, origin, registeredWorkspace(), SLUG);
        update("INSERT INTO review_status (review_id, workspace, slug, pr_id, author, provider_type, status, title,"
                + " repository_id) VALUES (?, ?, ?, ?, 'TEST-author', ?, 'completed', 'TEST title', CAST(? AS uuid))",
                reviewId(pr), registeredWorkspace(), SLUG, (long) pr, PROVIDER, id);
        charge(pr, CallRefs.reviewSlot("c" + pr, 1), ChargeKind.REVIEW, null,
                ChargeLine.metered(TokenType.INPUT, 10, RATE));
        exec("UPDATE llm_charge SET priced_at = now() - interval '1 hour' WHERE subject_id = '" + reviewId(pr) + "'");
        return id;
    }

    private void review(int pr, String author) {
        // A stable author id: a bare handle could be another account's, and is not ranked.
        update("INSERT INTO review_status (review_id, workspace, slug, pr_id, author, author_id, provider_type, status,"
                + " title, html_url, repository_id) VALUES (?, ?, ?, ?, ?, ?, ?, 'completed', 'TEST title', ?,"
                + " CAST(? AS uuid))", reviewId(pr), workspace, SLUG, (long) pr, author, "TEST-id-" + author, PROVIDER,
                SEED_ORIGIN + "/" + workspace + "/" + SLUG + "/pull/" + pr, seedRepository);
    }

    /** A posted finding: it has a thread on the forge. */
    private void finding(int pr, String path, String severity, String verdict) {
        update("INSERT INTO review_finding (review_id, round, path, start_line, end_line, severity, verdict,"
                + " thread_ref) VALUES (?, 1, ?, 1, 1, ?, ?, ?)", reviewId(pr), path, severity, verdict,
                "TEST-thread-" + UUID.randomUUID());
    }

    private void run() {
        update("INSERT INTO factory_run (run_id, provider_type, workspace, slug, subject, attempt, status, harness,"
                + " model, base_branch, base_commit, branch, repository_id) VALUES (?, ?, ?, ?, 'TEST-SUBJECT', 1,"
                + " 'queued', 'codex', ?, 'main', 'TESTSHA0', 'spire/TEST-SUBJECT', CAST(? AS uuid))",
                runId, PROVIDER, workspace, SLUG, MODEL, seedRepository);
    }

    /** A build charge of 100 input tokens; {@code cost} null with {@code UNKNOWN} is a call that came back unpriced. */
    private void runCharge(String callRef, String pricingMode, Long cost) {
        long tokens = cost == null ? 10L : 100L;
        update("INSERT INTO llm_charge (id, subject_id, subject_kind, capability, call_ref, kind, model, pricing_mode,"
                + " token_type, tokens, rate_millicents_per_million, cost_millicents)"
                + " VALUES (gen_random_uuid(), ?, 'RUN', 'BUILD', ?, 'BUILD', ?, ?, 'INPUT', ?, ?, ?)",
                runId, callRef, MODEL, pricingMode, tokens, cost == null ? null : RATE, cost);
    }

    private String seat() {
        UUID id = UUID.randomUUID();
        exec("INSERT INTO harness_credential (id, label, type, base_url, api_key, enabled, auth_mode)"
                + " VALUES ('" + id + "', 'TEST-dash-seat-" + id + "', 'TEST', 'https://TEST.invalid', 'TEST-secret',"
                + " TRUE, 'SUBSCRIPTION')");
        return id.toString();
    }

    private void update(String sql, Object... values) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) {
                ps.setObject(i + 1, values[i]);
            }
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("test SQL failed: " + sql, e);
        }
    }

    private void exec(String sql) {
        update(sql);
    }
}
