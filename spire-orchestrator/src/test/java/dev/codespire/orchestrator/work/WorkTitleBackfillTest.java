package dev.codespire.orchestrator.work;

import io.quarkus.test.junit.QuarkusTest;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Items that never had a title get one in the turns of {@link WorkTitleRecheck}. */
@QuarkusTest
class WorkTitleBackfillTest extends WorkTitleRecheckFixture {
    /** An item that ended before titles were kept: its ticket is closed, so no list ever names it. */
    @Test
    void anItemThatNeverHadATitleGetsItInItsTurn() throws Exception {
        discoverIdle();
        kept(1);
        forgetTitle(extraItems.getLast());
        assertEquals(1, shown().size());

        pass();

        assertEquals(2, shown().size());
    }

    /** No screen shows it, and there can be hundreds of them. */
    @Test
    void anItemThatTheListsLeaveOutNeedsNoTitle() throws Exception {
        discoverIdle();
        String ticket = kept(1).getFirst();
        forgetTitle(extraItems.getLast());
        executeWith("UPDATE work_item SET left_out=true WHERE id=?", extraItems.getLast());

        pass();

        assertEquals(0, reads(ticket));
    }

    private void forgetTitle(String id) throws SQLException {
        executeWith("UPDATE work_item SET title=NULL,title_changed_at=NULL,title_read_at=NULL,title_account=NULL,title_checked_at=NULL,"
                + "title_seen_at='-infinity' WHERE id=?", id);
    }
}
