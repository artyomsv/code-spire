package dev.codespire.orchestrator.work;

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.stubbing.StubMapping;
import dev.codespire.worksource.TicketTitle;
import dev.codespire.worksource.WorkPage;
import dev.codespire.worksource.WorkSource;
import dev.codespire.worksource.WorkSource.ListedIssue;
import dev.codespire.worksource.WorkSourceException;
import dev.codespire.worksource.WorkTicket;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.*;

/** A read that began before a newer one and ends after it changes nothing (artyomsv/code-spire#644). */
@QuarkusTest
class WorkTitleReadOrderTest extends WorkItemTitleFixture {
    @Inject
    WorkTitleAccess access;
    @Inject
    WorkScanWaits waits;
    @Inject
    WorkIdleItems idle;
    @Inject
    WorkScanBatch batch;
    @Inject
    WorkScanRecovery recovery;
    @jakarta.inject.Inject WorkTicketClosure closure;

    @Test
    void aSlowReadOfATicketCannotShowWhatANewerRefusalHid() throws Exception {
        discoverIdle();
        SlowTracker tracker = new SlowTracker(issue);
        tracker.meanwhile = this::refuseTheTicket;

        WorkSource.Fetch late = watched(tracker).fetch(issue);

        assertHidden();
        WorkTicket ticket = assertInstanceOf(WorkSource.Fetch.Found.class, late).ticket();
        store(ticket.observedTitle().labelled(ticket.currentLabels()));
        assertHidden();

        WorkTicket next = assertInstanceOf(WorkSource.Fetch.Found.class, watched(new SlowTracker(issue)).fetch(issue)).ticket();
        store(next.observedTitle().labelled(next.currentLabels()));
        assertEquals(RENAMED, title());
        assertEquals(Set.of(SlowTracker.CONFIDENTIAL), labels());
    }

    /** The scan has the page in its hands while another read of the ticket is refused. It does not read the ticket itself. */
    @Test
    void aSlowScanPageCannotShowWhatANewerRefusalHid() throws Exception {
        discoverLeftOut();
        WorkSourceScanner slow = new WorkSourceScanner() {
            @Override
            WorkPage<ListedIssue> awaitCandidates(Future<WorkPage<ListedIssue>> task)
                    throws InterruptedException, ExecutionException, TimeoutException {
                WorkPage<ListedIssue> page = super.awaitCandidates(task);
                refuseTheTicket();
                return page;
            }
        };
        slow.dataSource = dataSource;
        slow.sources = sources;
        slow.policies = policies;
        slow.store = store;
        slow.titles = titles;
        slow.titleRecheck = new WorkTitleRecheck() {
            @Override
            void afterScan(UUID id) { /* its reads are WorkTitleRecheckTest's subject */ }

            @Override
            boolean beforeScan(UUID id) {
                return false;
            }
        };
        slow.waits = waits;
        slow.idle = idle;
        slow.batch = batch;
        slow.recovery = recovery;
        slow.closure = closure;

        assertTrue(slow.scan(source));

        assertHidden();
    }

    @Test
    void aSlowListCannotShowWhatANewerRefusalOfTheListHid() throws Exception {
        discoverIdle();
        SlowTracker tracker = new SlowTracker(issue);
        tracker.meanwhile = () -> assertThrows(RuntimeException.class, () -> {
            SlowTracker refused = new SlowTracker(issue);
            refused.refuses = true;
            watched(refused).listedIssues(null);
        });

        WorkPage<ListedIssue> late = watched(tracker).listedIssues(null);

        assertHidden();
        ListedIssue listed = late.items().getFirst();
        store(listed.title().labelled(listed.labels()));
        assertHidden();

        watched(new SlowTracker(issue)).listedIssues(null);
        assertNotNull(title());
    }

    /** The other way round: the newer read shows that the account may still see it. */
    @Test
    void aSlowRefusalCannotHideWhatANewerReadSaw() throws Exception {
        discoverIdle();
        SlowTracker ticket = new SlowTracker(issue);
        ticket.refuses = true;
        ticket.meanwhile = () -> assertInstanceOf(WorkSource.Fetch.Found.class, watched(new SlowTracker(issue)).fetch(issue));
        // The refused ticket makes the client ask the list, which must not hide it for a reason of its own.
        ticket.listAnswers = true;

        assertTrue(watched(ticket).fetch(issue).accessLost());
        assertEquals(TITLE, title());

        SlowTracker list = new SlowTracker(issue);
        list.refuses = true;
        list.meanwhile = () -> watched(new SlowTracker(issue)).listedIssues(null);
        assertThrows(WorkSourceException.class, () -> watched(list).listedIssues(null));
        assertEquals(TITLE, title());
    }

    /** The page names an unchanged title, so only the time of the read is written. */
    @Test
    void anUnchangedTitleIsStillANewerReadThanASlowRefusal() throws Exception {
        discoverIdle();
        SlowTracker tracker = new SlowTracker(issue);
        tracker.refuses = true;
        tracker.listAnswers = true;
        tracker.meanwhile = () -> store(seen(TITLE, 0));

        assertTrue(watched(tracker).fetch(issue).accessLost());

        assertEquals(TITLE, title());
    }

    /** The same change time and other labels: only the start of the reads tells which labels are the present ones. */
    @Test
    void aSlowGoodReadCannotReplaceTheLabelsOfANewerOne() throws Exception {
        discoverIdle();
        TicketTitle slow = seen(TITLE, 0).labelled(Set.of("TEST-old")).startedAt(Instant.now().minusSeconds(1));
        store(seen(TITLE, 0).labelled(Set.of("TEST-new")));

        store(slow);

        assertEquals(Set.of("TEST-new"), labels());
    }

    private void refuseTheTicket() {
        StubMapping refusal = answer(path, aResponse().withStatus(404));
        assertTrue(sources.client(sources.get(source).orElseThrow()).fetch(issue).accessLost());
        forge.removeStub(refusal);
        assertHidden();
    }

    private WorkSource watched(WorkSource tracker) {
        return access.watched(sources.get(source).orElseThrow(), () -> tracker);
    }

    private void assertHidden() {
        assertDoesNotThrow(() -> {
            assertNull(title());
            assertNull(labels());
        });
    }

    private void store(TicketTitle ticket) {
        assertDoesNotThrow(() -> {
            try (Connection c = dataSource.getConnection()) {
                titles.refresh(c, Map.of(itemId, ticket));
            }
        });
    }

    private Set<String> labels() throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            return titles.labels(c, List.of(itemId)).get(itemId);
        }
    }

    private StubMapping answer(String url, ResponseDefinitionBuilder response) {
        return forge.stubFor(get(urlEqualTo(url)).willReturn(response));
    }
}
