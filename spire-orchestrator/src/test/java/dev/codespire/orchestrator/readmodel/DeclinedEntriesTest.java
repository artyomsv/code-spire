package dev.codespire.orchestrator.readmodel;

import dev.codespire.orchestrator.readmodel.ReviewProjection.ReconciliationEntry;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DeclinedEntriesTest {

    private static final String UNCHANGED = "UNCHANGED";
    private static final String ACKNOWLEDGED = "ACKNOWLEDGED";
    private static final String RECONCILE = "RECONCILE";

    private static ReconciliationEntry open(String thread) {
        return new ReconciliationEntry("major", "src/TEST.java:1", "TEST " + thread, UNCHANGED, "TEST", thread, null);
    }

    private static ReconciliationEntry declined(String thread, String note) {
        return new ReconciliationEntry("minor", "src/TEST.java:2", "TEST " + thread, ACKNOWLEDGED, note, thread, null,
                RECONCILE, "TEST-dev-id", "TEST-dev");
    }

    @Test
    void keepsEveryOtherEntryAndReplacesTheSameKeyInPlace() {
        ReconciliationEntry decline = declined("t-b", "TEST by design");

        List<ReconciliationEntry> out = DeclinedEntries.with(List.of(open("t-a"), open("t-b"), open("t-c")), decline);

        assertEquals(List.of(open("t-a"), decline, open("t-c")), out);
    }

    @Test
    void keepsAnEntryThatIsAlreadyDeclined() {
        ReconciliationEntry first = declined("t-b", "TEST first");

        List<ReconciliationEntry> out = DeclinedEntries.with(List.of(open("t-a"), first),
                declined("t-b", "TEST second"));

        assertEquals(List.of(open("t-a"), first), out);
    }

    @Test
    void appendsAnEntryWithANewKey() {
        ReconciliationEntry decline = declined("t-new", "TEST withdrawn");

        List<ReconciliationEntry> out = DeclinedEntries.with(List.of(open("t-a")), decline);

        assertEquals(List.of(open("t-a"), decline), out);
    }
}
