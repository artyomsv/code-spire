package dev.codespire.orchestrator.work;

import com.github.tomakehurst.wiremock.stubbing.StubMapping;
import dev.codespire.worksource.TicketTitle;
import dev.codespire.worksource.WorkSource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.*;

/** A stored title and its labels are shown only when the account has seen the ticket after every refusal (artyomsv/code-spire#644). */
@QuarkusTest
class WorkTitleVisibilityTest extends WorkItemTitleFixture {
    @Inject
    WorkTitleAccess access;

    @Test
    void aSourceThatComesBackShowsATicketOnlyWhenTheAccountHasSeenItAgain() throws Exception {
        discoverIdle();
        refuseTheSource();
        assertHidden();

        list(watched(omitting()));
        assertHidden();

        list(watched(new SlowTracker(issue)));
        assertShown();
    }

    /** A list of changes leaves out each ticket that did not change, so it too speaks only for the ones that it names. */
    @Test
    void aListOfChangesShowsOnlyTheTicketsThatItNames() throws Exception {
        discoverIdle();
        assertThrows(RuntimeException.class, () -> watched(refusing()).listedIssues(null, Instant.EPOCH));
        assertHidden();

        watched(omitting()).listedIssues(null, Instant.EPOCH);
        assertHidden();

        WorkSource.ListedIssue named = watched(new SlowTracker(issue)).listedIssues(null, Instant.EPOCH).items().getFirst();
        assertShown();
        assertNotNull(named.title().readStartedAt(), "a title without the start of its read is not stored");
    }

    /** The refusal began first and ends last. The newer list leaves the ticket out, so it does not speak for it. */
    @Test
    void aNewerListThatLeavesTheTicketOutDoesNotUndoASlowRefusalOfTheSource() throws Exception {
        discoverIdle();
        SlowTracker refusal = refusing();
        refusal.meanwhile = () -> list(watched(omitting()));

        assertThrows(RuntimeException.class, () -> list(watched(refusal)));
        assertHidden();

        read(watched(new SlowTracker(issue)));
        assertShown();
    }

    /** The check of omitted tickets gives a hidden one its turn, and the answer decides. The lists are empty: the full one, then the changes. */
    @Test
    void aTicketThatTheAccountCanNoLongerReadStaysHiddenAfterTheSourceCameBack() throws Exception {
        discoverIdle();
        String listing = "/repos/" + scope + "/issues?state=open&sort=created&direction=asc&per_page=100&page=1";
        StubMapping refusal = forge.stubFor(get(urlEqualTo(listing)).willReturn(aResponse().withStatus(403)));
        assertFalse(scanner.scan(source));
        forge.removeStub(refusal);
        lists(mapper.createArrayNode());
        StubMapping confidential = forge.stubFor(get(urlEqualTo(path)).willReturn(aResponse().withStatus(404)));
        forge.resetRequests();

        assertTrue(scanner.scan(source));

        assertEquals(1, forge.findAll(getRequestedFor(urlEqualTo(path))).size());
        assertHidden();

        forge.removeStub(confidential);
        assertTrue(scanner.scan(source));
        assertShown();
    }

    /** The other order of the two notes is in {@link WorkTitleReadOrderTest}. */
    @Test
    void aRefusalOfTheTicketThatIsNotedDuringANewerReadOfItHidesNothing() throws Exception {
        discoverIdle();

        refusedWhileOut(this::read, refusingTheTicketOnly());

        assertShown();
    }

    /** The other order of the two notes is in {@link WorkTitleReadOrderTest}. */
    @Test
    void aRefusalOfTheSourceThatIsNotedDuringANewerListHidesNoTicketOfTheList() throws Exception {
        discoverIdle();

        refusedWhileOut(WorkTitleVisibilityTest::list, refusing());

        assertShown();
    }

    /** The item's page reads the ticket and stores nothing of it. */
    @Test
    void aReadThatStoresNothingDoesNotDiscardTheLabelsOfASlightlyOlderOne() throws Exception {
        discoverIdle();
        TicketTitle delivery = seen(TITLE, 0).labelled(Set.of("TEST-new"));
        read(watched(new SlowTracker(issue)));

        store(delivery);

        assertEquals(Set.of("TEST-new"), labels());
    }

    @Test
    void aReadWithoutLabelsAndASlightlyOlderOneWithThemEachGiveWhatTheyHave() throws Exception {
        discoverIdle();
        TicketTitle first = seen(TITLE, 0).labelled(Set.of("TEST-first"));
        store(seen(RENAMED, 5));
        store(first);
        assertEquals(RENAMED, title());
        assertEquals(Set.of("TEST-first"), labels());

        store(seen(TITLE, 10).labelled(Set.of("TEST-second")));
        store(seen(RENAMED, 15));
        assertEquals(RENAMED, title());
        assertEquals(Set.of("TEST-second"), labels());
    }

    /** Every read moves a time. Only one that shows or hides the title makes the screens read again. */
    @Test
    void aReadSendsANoticeOnlyWhenItShowsOrHidesTheTitle() throws Exception {
        discoverIdle();
        try (NoticeTap tap = NoticeTap.listen()) {
            tap.drain(QUIET);
            read(watched(new SlowTracker(issue)));
            assertEquals(List.of(), tap.drain(QUIET), "it was shown before");

            refuseTheSource();
            assertEquals(List.of("*"), tap.drain(QUIET), "the refused source hides it");
            refuseTheSource();
            assertEquals(List.of(), tap.drain(QUIET), "it was hidden before");

            list(watched(new SlowTracker(issue)));
            assertEquals(List.of(itemId), tap.drain(QUIET), "the list shows it");
            read(watched(refusingTheTicketOnly()));
            assertEquals(List.of(itemId), tap.drain(QUIET), "the refused ticket hides it");
        }
    }

    /** The refused read begins first, and is noted while the good one is still out. */
    private void refusedWhileOut(Consumer<WorkSource> reading, SlowTracker refused) {
        CountDownLatch begun = new CountDownLatch(1);
        CountDownLatch out = new CountDownLatch(1);
        refused.meanwhile = () -> {
            begun.countDown();
            await(out);
        };
        WorkSource earlier = watched(refused);
        CompletableFuture<Void> refusal = new CompletableFuture<>();
        Thread.ofVirtual().start(() -> {
            try {
                reading.accept(earlier);
            } catch (RuntimeException expected) {
                // A refused list throws, and a refused ticket is an answer. Both are noted by now.
            } finally {
                refusal.complete(null);
            }
        });
        await(begun);
        SlowTracker good = new SlowTracker(issue);
        good.meanwhile = () -> {
            out.countDown();
            refusal.orTimeout(10, TimeUnit.SECONDS).join();
            assertHidden();
        };
        reading.accept(watched(good));
    }

    private static void await(CountDownLatch latch) {
        assertDoesNotThrow(() -> assertTrue(latch.await(10, TimeUnit.SECONDS)));
    }

    private void refuseTheSource() {
        assertThrows(RuntimeException.class, () -> list(watched(refusing())));
    }

    private static void list(WorkSource tracker) {
        tracker.listedIssues(null);
    }

    private void read(WorkSource tracker) {
        tracker.fetch(issue);
    }

    private SlowTracker omitting() {
        SlowTracker tracker = new SlowTracker(issue);
        tracker.omits = true;
        return tracker;
    }

    private SlowTracker refusing() {
        SlowTracker tracker = new SlowTracker(issue);
        tracker.refuses = true;
        return tracker;
    }

    /** The list still answers, so nothing is said about the source. */
    private SlowTracker refusingTheTicketOnly() {
        SlowTracker tracker = refusing();
        tracker.listAnswers = true;
        return tracker;
    }

    private WorkSource watched(SlowTracker tracker) {
        return access.watched(sources.get(source).orElseThrow(), () -> tracker);
    }

    private void assertShown() throws SQLException {
        assertEquals(TITLE, title());
        assertEquals(Set.of(), labels());
    }

    private void assertHidden() {
        assertDoesNotThrow(() -> {
            assertNull(title());
            assertNull(labels());
        });
    }

    private void store(TicketTitle ticket) throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            titles.refresh(c, Map.of(itemId, ticket));
        }
    }

    private Set<String> labels() throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            return titles.labels(c, List.of(itemId)).get(itemId);
        }
    }
}
