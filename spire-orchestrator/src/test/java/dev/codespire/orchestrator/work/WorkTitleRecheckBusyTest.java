package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.worksource.WorkSourceType;
import io.quarkus.arc.ClientProxy;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** A source that always has more to read than its budget allows (artyomsv/code-spire#638). */
@QuarkusTest
class WorkTitleRecheckBusyTest extends WorkScanFixture {
    /** Three requests each, so a pass over them needs more than two windows. */
    private static final int BUSY_TICKETS = 70;
    private static final int MOST_SCANS = 20;
    private static final Duration OVER_A_WINDOW = Duration.ofMinutes(6);

    @Inject WorkTitleRecheck recheck;

    @Test
    void aScanThatSpendsItsFullShareInEveryWindowStillChecksTheOtherTicketsInTurn() throws Exception {
        List<Integer> quiet = IntStream.rangeClosed(11, 16).boxed().toList();
        lists(tickets(quiet));
        assertTrue(scanner.scan(source));
        ObjectNode[] busy = tickets(IntStream.range(0, BUSY_TICKETS).map(number -> 101 + number).boxed().toList());
        lists(busy);
        listsChanged(busy);
        expectFullPass();

        assertEquals(Set.of(), checkedInOneWindow(quiet), "the first one reads the page until its share is spent");
        Set<Integer> checked = new TreeSet<>(checkedInOneWindow(quiet));
        assertEquals(WorkTitleRecheck.TICKETS_PER_PASS, checked.size(), "the pass is paused inside its page");
        assertEquals(1, count("SELECT count(*) FROM work_source WHERE id=? AND scan_batch IS NOT NULL", source));
        checked.addAll(checkedInOneWindow(quiet));

        assertEquals(Set.copyOf(quiet), checked);
    }

    /** No list names the quiet tickets after a refusal of the source ended, so only their turn shows them, inside the same budget. */
    @Test
    void hiddenTicketsComeBackInTheirTurnWhileTheScanSpendsItsFullShare() throws Exception {
        List<Integer> quiet = IntStream.rangeClosed(11, 16).boxed().toList();
        lists(tickets(quiet));
        assertTrue(scanner.scan(source));
        assertEquals(6, shown(quiet));
        ObjectNode[] busy = tickets(IntStream.range(0, BUSY_TICKETS).map(number -> 101 + number).boxed().toList());
        lists(busy);
        listsChanged(busy);
        expectFullPass();
        execute("UPDATE work_source SET titles_refused_at=now() WHERE id=?", source);

        checkedInOneWindow(quiet);
        assertEquals(0, shown(quiet), "the list answered, and it named none of them");
        checkedInOneWindow(quiet);
        assertEquals(WorkTitleRecheck.TICKETS_PER_PASS, shown(quiet));
        checkedInOneWindow(quiet);
        assertEquals(6, shown(quiet));
    }

    private int shown(List<Integer> numbers) throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            return titles.read(c, numbers.stream().map(this::id).toList()).size();
        }
    }

    /** The scan before began in the old window and the scan after begins in the new one, so neither sees a window start. */
    @Test
    void aWindowThatBeginsInsideAScanDoesNotCostTheRound() throws Exception {
        List<Integer> quiet = IntStream.rangeClosed(11, 13).boxed().toList();
        lists(tickets(quiet));
        assertTrue(scanner.scan(source));
        ObjectNode[] busy = tickets(IntStream.range(0, BUSY_TICKETS).map(number -> 101 + number).boxed().toList());
        lists(busy);
        listsChanged(busy);
        expectFullPass();
        AtomicBoolean windowEnded = new AtomicBoolean();
        forge.addMockServiceRequestListener((request, response) -> {
            if (request.getUrl().equals(path(101)) && windowEnded.compareAndSet(false, true)) aWindowPasses();
        });
        forge.resetRequests();

        assertTrue(scanner.scan(source));
        assertTrue(windowEnded.get());
        assertEquals(1, count("SELECT count(*) FROM work_source WHERE id=? AND scan_batch IS NOT NULL"
                + " AND scan_resume_at IS NULL AND scan_spent_since>now()-interval '1 minute'", source), "a new window, and the pass is open");
        assertEquals(List.of(0, 0, 0), quiet.stream().map(number -> reads(path(number))).toList());

        assertTrue(scanner.scan(source));
        assertEquals(List.of(1, 1, 1), quiet.stream().map(number -> reads(path(number))).toList());
        assertTrue(scanner.scan(source));
        assertEquals(List.of(1, 1, 1), quiet.stream().map(number -> reads(path(number))).toList(), "one round is enough for this window");
        assertTrue(count("SELECT scan_spent FROM work_source WHERE id=?", source) <= WorkScanWaits.REQUEST_BUDGET);
    }

    /** The time that a slow tracker takes: the window ends, and the last round is as long ago. */
    private void aWindowPasses() {
        try {
            execute("UPDATE work_source SET scan_spent_since=now()-interval '6 minutes' WHERE id=?", source);
        } catch (SQLException failure) {
            throw new IllegalStateException(failure);
        }
        ClientProxy.unwrap(recheck).waitsSince.computeIfPresent(source,
                (id, since) -> Timestamp.from(since.toInstant().minus(OVER_A_WINDOW)));
    }

    @Test
    void theShareOfTheScanLeavesRoomForAWholeRound() {
        assertEquals(WorkScanWaits.REQUEST_BUDGET - 5, WorkScanWaits.scanShare(WorkSourceType.GITHUB));
        assertEquals(WorkScanWaits.REQUEST_BUDGET - 5, WorkScanWaits.scanShare(WorkSourceType.GITLAB));
        assertEquals(WorkScanWaits.REQUEST_BUDGET - 6, WorkScanWaits.scanShare(WorkSourceType.JIRA));
    }

    private ObjectNode[] tickets(List<Integer> numbers) {
        return numbers.stream().map(this::labelled).toArray(ObjectNode[]::new);
    }

    /** Scans through one new window until its budget pauses the source; gives the quiet tickets that were read in it. */
    private Set<Integer> checkedInOneWindow(List<Integer> quiet) throws SQLException {
        execute("UPDATE work_source SET scan_resume_at=NULL,scan_spent_since=now()-interval '6 minutes' WHERE id=?", source);
        forge.resetRequests();
        int scans = 0;
        while (scanner.scan(source)) assertTrue(++scans < MOST_SCANS, "the budget never paused the scan");

        int sent = forge.getAllServeEvents().size();
        assertTrue(sent >= WorkScanWaits.scanShare(WorkSourceType.GITHUB), "the scan spent its full share, and not " + sent);
        assertTrue(sent <= WorkScanWaits.REQUEST_BUDGET, "the window sent " + sent);
        assertEquals(sent, count("SELECT scan_spent FROM work_source WHERE id=?", source));
        assertEquals(1, count("SELECT count(*) FROM work_source WHERE id=? AND scan_resume_at>now()", source));
        Set<Integer> read = new TreeSet<>();
        for (int number : quiet) if (reads(path(number)) > 0) read.add(number);
        return read;
    }
}
