package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.event.WorkItemIds;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPolicy;
import dev.codespire.contract.work.WorkPolicyLimits;
import dev.codespire.worksource.*;
import io.quarkus.test.junit.QuarkusMock;
import java.util.*;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** One private WireMock journal, partitioned at synchronous caller boundaries. See docs/factory/REQUEST-BASELINE.md. */
final class WorkRequestTrace {
    private record Fixture(String name, String id, String path, ObjectNode ticket) {}
    private final WorkItemIntakeIT test;
    private final List<Fixture> fixtures = new ArrayList<>();
    private final String repository;
    private final String list;

    WorkRequestTrace(WorkItemIntakeIT test) {
        this.test = test;
        repository = "/repos/" + test.scope;
        list = repository + "/issues?state=open&sort=created&direction=asc&per_page=100&page=";
    }

    void measure() throws Exception {
        enableAttempt();
        seedPages();
        assertTrue(record("setup").get("TEST-shared").metadata > 0);
        scan("discovery");
        assertEquals("awaiting_input", test.store.load(test.itemId).workflowStatus());
        resumeControl();
        checkMix();
        scan("unchanged-1");
        scan("unchanged-2");
        checkMix();

        for (int round = 1; round <= 2; round++) {
            test.poller.drain();
            record("activity-" + round);
        }
        pollingControl();
        replayDeliveries();
        checkMix();
        assertNull(test.transitions.observe(test.store.load(test.itemId)).evidence().failure());
        record("observe");
        replayCommentEffect();
    }

    private void resumeControl() throws Exception {
        // Same execution boundary as WorkPolicyFixture. Start an actual attempt without a worker.
        QuarkusMock.installMockForType(new WorkPhaseCapability() {
            @Override public boolean available(WorkItemEvent item, String phase) { return true; }
        }, WorkPhaseCapability.class);
        assertEquals(200, test.transitions.resume(test.itemId, test.store.history(test.itemId).size(), false).status());
        record("resume");
    }

    private void replayDeliveries() throws Exception {
        for (var fixture : List.of(fixtures.getFirst(), fixtures.getLast())) {
            var delivery = test.signed("900123", fixture.ticket);
            assertTrue(fixture.id.equals(test.intake.accept(delivery)));
            record("delivery-" + fixture.name);
            assertTrue(fixture.id.equals(test.intake.accept(delivery)));
            record("redelivery-" + fixture.name);
        }
    }

    private void replayCommentEffect() throws Exception {
        UUID effect = UUID.randomUUID();
        test.effects.enqueue(effect, test.itemId, test.count("SELECT revision FROM work_item WHERE id=?", test.itemId),
                WorkSourceEffects.Kind.COMMENT, "TEST-comment");
        assertTrue(test.effects.dispatch(effect));
        var sent = record("effect").get("TEST-A");
        assertEquals(1, sent.commentReads);
        assertEquals(1, sent.commentWrites);
        assertFalse(test.effects.dispatch(effect));
        record("effect-replay");
    }

    // The parity profile has zero execution budgets. Keep its modes and give the control a run budget.
    private void enableAttempt() {
        var policy = test.policies.get(test.repository);
        var profile = policy.ceiling();
        test.policies.createVersion(new WorkPolicy.Profile(profile.id(), profile.name(), 2, profile.precedence(),
                profile.modes(), new WorkPolicyLimits(3600, 5, 20, 7200, 2_000_000, 40, Set.of())));
        var pin = new WorkPolicyRegistry.Pin(profile.id(), 2);
        test.policies.save(test.repository, new WorkPolicyRegistry.Input(policy.revision(), pin, Map.of(WorkFixture.LABEL, pin)));
    }

    private void seedPages() {
        var source = test.sources.get(test.source).orElseThrow();
        var first = test.mapper.createArrayNode();
        // Eleven tickets with no factory label: before artyomsv/code-spire#638 each one was read and got an item.
        for (int i = 1; i <= 11; i++) {
            first.add(seedIdleIssue(source, i));
        }
        test.forge.stubFor(get(urlEqualTo(list + 1)).willReturn(okJson(first.toString())
                .withHeader("Link", next(list + 2))));
        seedActiveIssue();
        // A later pass asks for the changed tickets only, and nothing changes in this trace.
        test.forge.stubFor(get(urlPathEqualTo(repository + "/issues")).withQueryParam("since", matching(".+")).willReturn(okJson("[]")));
    }

    private ObjectNode seedIdleIssue(WorkSourceRegistry.Source source, int i) {
        int number = 100 + i;
        int stable = 51000 + i;
        var ticket = test.ticket().put("id", stable).put("number", number)
                .put("html_url", test.forge.baseUrl() + "/" + test.scope + "/issues/" + number);
        ticket.putArray("labels");
        var ref = new WorkIssueRef(source.type(), source.origin(), source.projectId(), Integer.toString(stable));
        String id = WorkItemIds.of(source.scm(), source.forgeOrigin(), source.repository(), ref);
        test.extraItems.add(id);
        String path = repository + "/issues/" + number;
        fixtures.add(new Fixture("TEST-I" + i, id, path, ticket));
        test.forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(ticket.toString())));
        test.forge.stubFor(get(urlEqualTo(timeline(path, 1))).willReturn(okJson("[]")));
        return ticket;
    }

    private void seedActiveIssue() {
        var active = test.ticket();
        fixtures.add(new Fixture("TEST-A", test.itemId, test.path, active));
        test.forge.stubFor(get(urlEqualTo(list + 2)).willReturn(okJson(test.mapper.createArrayNode().add(active).toString())));
        test.forge.stubFor(get(urlEqualTo(timeline(test.path, 1))).willReturn(okJson("[]")
                .withHeader("Link", next(timeline(test.path, 2)))));
        test.forge.stubFor(get(urlEqualTo(timeline(test.path, 2))).willReturn(
                okJson(test.mapper.createArrayNode().add(test.labelEvent("900123")).toString())));
        test.forge.stubFor(get(urlEqualTo(test.path + "/comments?per_page=100&page=1")).willReturn(okJson("[]")));
        test.forge.stubFor(post(urlEqualTo(test.path + "/comments")).willReturn(okJson("{\"id\":70001}")));
    }

    private String next(String url) { return "<" + test.forge.baseUrl() + url + ">; rel=\"next\""; }
    private static String timeline(String path, int page) { return path + "/timeline?per_page=100&page=" + page; }

    private void checkMix() {
        for (var f : fixtures) {
            var item = test.store.load(f.id);
            if (f.id.equals(test.itemId)) assertEquals("active", item.workflowStatus(), f.name);
            else assertNull(item, f.name);
        }
    }

    private void scan(String caller) throws Exception {
        int sweeps = 0;
        do {
            assertTrue(++sweeps <= fixtures.size());
            assertTrue(test.scanner.scan(test.source));
        } while (test.count("SELECT count(*) FROM work_source WHERE id=? AND (scan_batch IS NOT NULL OR scan_cursor IS NOT NULL)",
                test.source) != 0);
        assertEquals(0, test.count("SELECT count(*) FROM work_scan_candidate WHERE source_id=?", test.source));
        System.out.println("TEST_SWEEPS " + caller + " " + sweeps);
        boolean discovery = caller.equals("discovery");
        assertEquals(discovery ? 1 : 0, reads(list + 1));
        assertEquals(discovery ? 1 : 0, reads(list + 2));
        assertEquals(discovery ? 2 : 1, sweeps);
        var rows = record(caller);
        for (var fixture : fixtures) {
            if (fixture.id.equals(test.itemId)) continue;
            assertEquals(new Counts(0, 0, 0, 0, 0, 0, 0), rows.get(fixture.name), caller + " " + fixture.name);
        }
        // One client for each page. The item's ticket did not change after discovery, so only its title is checked: a client
        // and one read (artyomsv/code-spire#643). The resume read the ticket after discovery, and a good read counts as that
        // check (artyomsv/code-spire#644), so the first unchanged pass needs none.
        boolean titleCheck = caller.equals("unchanged-2");
        int pages = discovery ? 2 : 1;
        assertEquals(new Counts(discovery || titleCheck ? 2 : 1, pages, 0, 0, 0, 0, 0), rows.get("TEST-shared"), caller);
        assertEquals(discovery ? new Counts(0, 0, 2, 1, 1, 0, 0) : new Counts(0, 0, titleCheck ? 1 : 0, 0, 0, 0, 0), rows.get("TEST-A"), caller);
    }

    private int reads(String url) {
        return test.forge.findAll(getRequestedFor(urlEqualTo(url))).size();
    }

    private record Counts(int metadata, int lists, int issues, int timeline1, int timeline2,
                          int commentReads, int commentWrites) {
        int emit(String caller, String fixture) {
            int total = metadata + lists + issues + timeline1 + timeline2 + commentReads + commentWrites;
            System.out.printf("TEST_HTTP | %s | %s | %d | %d | %d | %d | %d | %d | %d | %d |%n",
                    caller, fixture, metadata, lists, issues, timeline1, timeline2, commentReads, commentWrites, total);
            return total;
        }
    }

    /** Count disjoint method/endpoint matches independently of journal size. Never stringify a request. */
    private Map<String, Counts> record(String caller) {
        var shared = new Counts(reads(repository) + reads("/users/TEST-person") + reads("/user/900123"),
                test.forge.findAll(getRequestedFor(urlPathEqualTo(repository + "/issues"))).size(), 0, 0, 0, 0, 0);
        int total = shared.emit(caller, "TEST-shared");
        Map<String, Counts> rows = new LinkedHashMap<>();
        rows.put("TEST-shared", shared);
        for (var f : fixtures) {
            String comments = f.path + "/comments";
            var counts = new Counts(0, 0, reads(f.path), reads(timeline(f.path, 1)), reads(timeline(f.path, 2)),
                    test.forge.findAll(getRequestedFor(urlPathEqualTo(comments))).size(),
                    test.forge.findAll(postRequestedFor(urlPathEqualTo(comments))).size());
            total += counts.emit(caller, f.name);
            rows.put(f.name, counts);
        }
        assertEquals(test.forge.getAllServeEvents().size(), total, caller + " unclassified HTTP traffic");
        assertTrue(test.forge.findAllUnmatchedRequests().isEmpty(), caller);
        test.forge.resetRequests();
        return rows;
    }

    /** Keep the real drain and store, substituting only the source port on a local poller. */
    private void pollingControl() {
        var control = new WorkActivityPoller();
        control.dataSource = test.dataSource;
        control.store = test.store;
        var port = new PollingRegistry();
        control.sources = port;
        for (int round = 1; round <= 2; round++) {
            port.clients = 0;
            port.activities.clear();
            control.drain();
            String caller = "control-" + round;
            record(caller);
            System.out.printf("TEST_PORT %s TEST-shared clients %d%n", caller, port.clients);
            for (var f : fixtures) {
                int calls = port.activities.getOrDefault(f.ticket.path("number").asText(), 0);
                System.out.printf("TEST_PORT %s %s activities %d%n", caller, f.name, calls);
                if (f.id.equals(test.itemId)) assertEquals(1, calls);
            }
            assertEquals(port.clients, port.activities.values().stream().mapToInt(Integer::intValue).sum());
        }
    }

    private final class PollingRegistry extends WorkSourceRegistry {
        int clients;
        final Map<String, Integer> activities = new HashMap<>();

        @Override public Optional<Source> get(UUID id) {
            assertTrue(test.source.equals(id), "Run the trace on an isolated test database");
            return test.sources.get(id);
        }
        @Override public boolean mayPollActivities(Source source) { return true; }
        @Override public WorkSource client(Source source) {
            clients++;
            return new WorkSource() {
                @Override public boolean pollsActivities() { return true; }
                @Override public WorkPage<WorkSourceActivity> activities(WorkIssueLocation issue, String cursor) {
                    activities.merge(issue.issueKey(), 1, Integer::sum);
                    return new WorkPage<>(List.of(), null);
                }
                @Override public Set<Capability> capabilities() { return Set.of(); }
                @Override public WorkPage<WorkIssueLocation> candidates(String cursor) { throw new AssertionError("list"); }
                @Override public Fetch fetch(WorkIssueLocation issue) { throw new AssertionError("issue"); }
                @Override public WorkPage<LabelEvent> labelEvents(WorkIssueLocation issue, String cursor) {
                    throw new AssertionError("timeline");
                }
                @Override public String comment(WorkIssueLocation issue, String text, String key) { throw new AssertionError("comment"); }
                @Override public void transition(WorkIssueLocation issue, String status, String key) { throw new AssertionError("transition"); }
            };
        }
    }
}
