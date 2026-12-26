package dev.codespire.orchestrator.work;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Every table a work-item read can reach has a change-feed decision (spec §6, "coverage check"). The files are derived
 * from the {@code @Inject} graph of the work-item resources and the static calls in it, not listed, because a read's SQL
 * often sits one class away. A class that only static calls reach has no beans there, so its injected fields are not followed.
 *
 * <p>The graph also walks the action (POST) helpers, so it over-approximates; the tables only actions or background
 * jobs reach are EXEMPT with that reason, traced on 2026-10-29. Limits: a GET that starts reading an already-exempt
 * table is not caught here; a table new to the graph is. SQL that is only a constant of another class is not followed.
 */
@QuarkusTest
class WorkItemChangeCoverageTest {

    private static final Path SOURCES = Path.of("src/main/java/dev/codespire/orchestrator");
    private static final List<String> RESOURCES = List.of("WorkItemResource", "WorkItemRepositoryResource",
<<<<<<< HEAD
            "WorkResumeResource", "WorkDraftResource", "WorkStepsResource", "WorkGateResource", "FactoryQueueResource",
            "WorkItemReviewResource");
=======
            "WorkDraftResource", "WorkStepsResource", "WorkGateResource", "FactoryQueueResource",
            "WorkItemReviewResource", "WorkLimitRaiseResource");
>>>>>>> spire-base-40dc438ea5e076ae65a95c69a0fa981df8add93f
    private static final Pattern INJECTED = Pattern.compile(
            "@Inject\\s+(?:@\\w+(?:\\([^)]*\\))?\\s+)*(?:(?:public|protected|private|final)\\s+)*(?:[\\w.]+\\.)?([A-Z]\\w*)(?:<[^>]*>)?\\s+\\w+\\s*;");
    /** A call or a method reference: the class at the start of {@code SlotRows.open(}, {@code A.Nested.of(} and {@code A::read}. */
    private static final Pattern STATIC_CALL = Pattern.compile("(?<![\\w.])([A-Z]\\w*)(?:\\.[A-Z]\\w*)*(?:\\.[a-z]\\w*\\(|::\\w)");
    private static final Pattern READ = Pattern.compile("(?i)\\b(?:from|join)\\s+([a-z_]+)");

    /** The title on work_item (V172) is shown and its labels (V180) are searched, so a change of either sends a notice; the times beside them are bookkeeping, until one of them shows or hides the title. */
    private static final Set<String> ITEM = Set.of("work_item", "work_item_gate", "work_run_effect", "work_land_effect",
            "work_item_preparation_attempt", "work_tracker_outbox", "work_step_summary", "work_item_artifact", "work_review_fix",
            "work_check_log_notice", "work_restart_close", "factory_run", "llm_charge", "work_delivery_effect");
    private static final Set<String> SHARED = Set.of("repository_land_settings", "repository_agent_internet", "repository", "work_source", "work_source_actor",
            "scm_provider", "repository_account");
    private static final String ACTION_ONLY = "reached only by an action or a background job; no work-item GET reads it";
    private static final String QUEUE = "covered: FactoryQueue sends '*' when the view of the queue changes (FactoryQueueNotices)";
    private static final String REVIEW = "covered: WorkItemReviewResource reads it, and the page re-reads that on the reviews feed"
            + " (ReviewChangeNotices, useReviewChanges)";
    private static final String RETRY_GUARD = "not shown: WorkAutomaticRetryFacts asks it whether something is still at work, and"
            + " automaticRetry on the item page leaves that answer out";
    private static final Map<String, String> EXEMPT = exempt();

    @Inject DataSource dataSource;

    @Test
    void everyTableAWorkItemReadSelectsHasADecision() throws Exception {
        Map<String, String> sources = sources();
        Set<String> tables = tables();
        Set<String> triggered = triggeredTables();
        List<String> missing = new ArrayList<>();
        for (String resource : RESOURCES) {
            Set<String> reached = reached(sources, resource, tables);
            assertFalse(reached.isEmpty(), resource + " reaches no table: the derivation is broken, not the map");
            for (String table : reached) {
                if (ITEM.contains(table) || SHARED.contains(table)) {
                    if (!triggered.contains(table)) missing.add(table + " (missing work_item_changed_ trigger)");
                } else if (!EXEMPT.containsKey(table)) {
                    missing.add(table + " (read via " + resource + "): add an item trigger, a shared trigger, or an EXEMPT reason");
                }
            }
        }
        assertEquals(List.of(), missing.stream().distinct().sorted().toList());
    }

    @Test
    void everyTriggeredTableIsInTheMap() throws Exception {
        Set<String> unmapped = new TreeSet<>(triggeredTables());
        unmapped.removeAll(ITEM);
        unmapped.removeAll(SHARED);
        assertEquals(Set.of(), unmapped, "a table with a work_item_changed_ trigger must be ITEM or SHARED here");
    }

    @Test
    void aTableThatOnlyAStaticHelperReadsIsFound() {
        Map<String, String> sources = Map.of(
                "TestResource.java", "class TestResource { @Inject TestBean bean; }",
                "TestBean.java", "class TestBean { void read() { TestHelper.open(c); rows.map(TestMapper::row); } }",
                "TestHelper.java", "class TestHelper { @Inject TestOther other; static void open() { sql(\"SELECT 1 FROM test_helper\"); } }",
                "TestMapper.java", "class TestMapper { static void row() { sql(\"SELECT 1 FROM test_mapper\"); } }",
                "TestOther.java", "class TestOther { void read() { sql(\"SELECT 1 FROM test_other\"); } }");

        assertEquals(Set.of("test_helper", "test_mapper"),
                reached(sources, "TestResource", Set.of("test_helper", "test_mapper", "test_other")));
    }

    private static Set<String> reached(Map<String, String> sources, String resource, Set<String> tables) {
        Set<String> beans = beans(sources, resource);
        Set<String> seen = new HashSet<>();
        Deque<String> queue = new ArrayDeque<>(beans);
        Map<String, List<String>> byType = sources.keySet().stream()
                .collect(Collectors.groupingBy(file -> Path.of(file).getFileName().toString().replace(".java", "")));
        while (!queue.isEmpty()) {
            String file = queue.pop();
            if (!seen.add(file)) continue;
            Matcher called = STATIC_CALL.matcher(sources.get(file));
            while (called.find()) queue.addAll(byType.getOrDefault(called.group(1), List.of()));
        }
        Set<String> reached = new TreeSet<>();
        for (String file : seen) {
            Matcher read = READ.matcher(sources.get(file));
            while (read.find()) if (tables.contains(read.group(1).toLowerCase())) reached.add(read.group(1).toLowerCase());
        }
        return reached;
    }

    private static Set<String> beans(Map<String, String> sources, String resource) {
        Set<String> beans = new HashSet<>();
        Deque<String> queue = new ArrayDeque<>(declaring(sources, resource));
        while (!queue.isEmpty()) {
            String file = queue.pop();
            if (!beans.add(file)) continue;
            Matcher injected = INJECTED.matcher(sources.get(file));
            while (injected.find()) queue.addAll(declaring(sources, injected.group(1)));
        }
        return beans;
    }

    /** The files that declare {@code type}: its class, or a class implementing it (an interface's beans). */
    private static List<String> declaring(Map<String, String> sources, String type) {
        Pattern declares = Pattern.compile("\\bclass\\s+" + type + "\\b|\\bimplements\\s+[\\w\\s,.<>]*\\b" + type + "\\b");
        return sources.entrySet().stream().filter(entry -> declares.matcher(entry.getValue()).find()).map(Map.Entry::getKey).toList();
    }

    private static Map<String, String> sources() throws IOException {
        Map<String, String> sources = new HashMap<>();
        try (Stream<Path> files = Files.walk(SOURCES)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) sources.put(file.toString(), Files.readString(file));
        }
        assertTrue(sources.size() > 100, "read " + sources.size() + " sources from " + SOURCES.toAbsolutePath());
        return sources;
    }

    private Set<String> tables() throws SQLException {
        return names("SELECT table_name FROM information_schema.tables WHERE table_schema = 'orchestrator'");
    }

    private Set<String> triggeredTables() throws SQLException {
        return names("""
                SELECT DISTINCT c.relname FROM pg_trigger t JOIN pg_class c ON c.oid = t.tgrelid
                JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = 'orchestrator' AND NOT t.tgisinternal AND t.tgname LIKE 'work\\_item\\_changed\\_%'""");
    }

    private Set<String> names(String sql) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            Set<String> names = new TreeSet<>();
            while (rs.next()) names.add(rs.getString(1));
            return names;
        }
    }

    private static Map<String, String> exempt() {
        Map<String, String> exempt = new HashMap<>();
        exempt.put("event_log", "covered: WorkItemStore.append upserts work_item in the same transaction as every work-item event");
<<<<<<< HEAD
        exempt.put("build_store", "uncached checkpoint probe repeated on resume and before dispatch");
        exempt.put("build_store_selection", ACTION_ONLY);
        // The uncached resume preview is a snapshot. The command and queue claim reread parked evidence.
        exempt.put("work_land_observation", "uncached resume preview rechecks pending merge observations on submit");
        exempt.put("work_phase_attempt", "attempt changes accompany a work_item event");
        exempt.put("work_run_hold_outbox", "takeover and release decisions accompany a work_item event");
        exempt.put("work_verify_effect", QUEUE);
        exempt.put("work_prepare_effect", QUEUE);
=======
        List.of("work_verify_effect", "work_prepare_effect", "run_worker", "run_worker_hold").forEach(table -> exempt.put(table, QUEUE));
>>>>>>> spire-base-40dc438ea5e076ae65a95c69a0fa981df8add93f
        exempt.put("operator_seen", "accepted staleness: only the display name beside a past decision");
        exempt.put("llm_catalog_state", "not a work-item read: the model catalog is held in memory and swapped on"
                + " llm_catalog_changed; no work-item screen shows the row");
        exempt.put("review_status", REVIEW + "; " + RETRY_GUARD);
        exempt.put("review_thread", REVIEW + "; LandThreads reads it too, as a land gate opens and at land, and the"
                + " screens show the list stored on work_item_gate and work_land_effect");
        exempt.put("review_deferred_finding", REVIEW);
        exempt.put("review_event", "not a work-item read: the review page's timeline, in the class whose rows the Review step reads");
        exempt.put("review_finding", "not a work-item read: FindingRows writes it, and DeferredFindings only binds values"
                + " with that class");
        exempt.put("run_cancel", "covered: automaticRetry on the item page asks whether a person cancelled a run of the round, and"
                + " the end of that run changes factory_run, which notifies");
        exempt.put("repository_fix_settings", "not a work-item read: the bell's row for a /fix that cannot run, reached through"
                + " AttentionBroadcaster; no work-item screen shows the switch");
        exempt.put("review_restart", "not a work-item read: the bell and the review page read a failed review's restart");
        exempt.put("work_run_hold_outbox", "accepted staleness: the Raise limits preview reads it once when its panel opens, no notice"
                + " repeats that read, and the raise checks the row again under the item lock; else only a gate answer reads it. "
                + RETRY_GUARD);
        exempt.put("review_checks_wait", RETRY_GUARD + "; else only actions read it: explicit Recheck checks the skipped review"
                + " under lock before starting another review attempt");
        exempt.put("build_store", "accepted staleness: the Raise limits preview reads once whether the store of a checkpoint was"
                + " deleted, and the raise checks it again under the item lock; else only actions read it");
        for (String table : List.of("forge_api_usage", "forge_api_limit", "forge_api_refusal")) {
            exempt.put(table, "not a work-item read: the bell's forge API limit rows and the usage read; no work-item"
                    + " screen shows an account's requests");
        }
<<<<<<< HEAD
        for (String table : List.of("harness_credential", "context_provider",
                "provider_author", "repository_fix_actor", "work_activity_interval", "work_activity_receipt",
                "review_checks_wait",
=======
        for (String table : List.of("autonomy_profile", "autonomy_profile_version", "work_label_mapping", "work_repository_policy",
                "harness_catalogue", "harness_credential", "llm_model", "llm_model_rate", "llm_provider", "context_provider",
                "provider_author", "repository_fix_actor", "repository_build_defaults", "work_activity_interval", "work_activity_receipt", "work_land_observation",
                "work_phase_attempt", "build_store_selection",
>>>>>>> spire-base-40dc438ea5e076ae65a95c69a0fa981df8add93f
                // Deleting a key asks whether a review round recorded it.
                "review_key_use",
                // The attention feed's reads, reached through AttentionBroadcaster from writers.
                "app_setting", "dlq_entry")) {
            exempt.put(table, ACTION_ONLY);
        }
        for (String table : List.of("autonomy_profile", "autonomy_profile_version", "work_label_mapping",
                "work_repository_policy", "repository_build_defaults", "harness_catalogue", "llm_model", "llm_model_rate", "llm_provider")) {
            exempt.put(table, "Resume preview is an uncached snapshot. Recheck policy and setup on every decision.");
        }
        return Map.copyOf(exempt);
    }
}
