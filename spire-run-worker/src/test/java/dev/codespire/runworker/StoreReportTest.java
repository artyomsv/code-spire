package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;

class StoreReportTest {
    private final StoreReport report = new StoreReport();

    @Test
    void anUploadSaysHowLargeItsObjectIs() {
        report.accept("starting");
        report.accept("{\"event\":\"stored\",\"bytes\":4096}");

        assertEquals(OptionalLong.of(4096), report.bytes());
        assertTrue(report.failure().isEmpty());
    }

    @Test
    void aFailureNamesItsCause() {
        report.accept("{\"event\":\"store_failed\",\"cause\":\"access_denied\"}");

        assertEquals(Optional.of("access_denied"), report.failure());
        assertTrue(report.bytes().isEmpty());
    }

    /** The cause goes to a screen, so only a word of the known form is passed on. */
    @Test
    void aCauseThatIsNoWordIsNotRepeated() {
        report.accept("{\"event\":\"store_failed\",\"cause\":\"https://TEST.invalid/?X-Amz-Signature=TEST\"}");

        assertEquals(Optional.of("other"), report.failure());
    }

    @Test
    void aSizeThatIsNoNumberIsNoUpload() {
        report.accept("{\"event\":\"stored\",\"bytes\":\"4096\"}");

        assertTrue(report.bytes().isEmpty());
        assertEquals(Optional.of("other"), report.failure());
    }

    @Test
    void otherLinesSayNothing() {
        report.accept("{\"event\":\"checkpoint\",\"bytes\":1}");
        report.accept("[]");

        assertTrue(report.bytes().isEmpty());
        assertTrue(report.failure().isEmpty());
    }
}
