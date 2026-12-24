package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.worksource.WorkSourceType;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** A source that always has more to read than its budget allows (artyomsv/code-spire#638). */
@QuarkusTest
class WorkTitleRecheckBusyTest extends WorkScanFixture {
    /** Three requests each, so a pass over them needs more than two windows. */
    private static final int BUSY_TICKETS = 70;
    private static final int MOST_SCANS = 20;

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
