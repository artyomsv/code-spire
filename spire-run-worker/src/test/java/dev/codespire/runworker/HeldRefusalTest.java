package dev.codespire.runworker;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.Finalization;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import java.util.logging.StreamHandler;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HeldRefusalTest {
    @Test
    void aRefusalSurvivesFinishFailureWithItsUsageAndWithoutRemoteText() throws Exception {
        WorkRunWorkerTest fixture = new WorkRunWorkerTest();
        fixture.wire();
        try {
            fixture.publisherLines = List.of("""
                    {"event":"failed","cause":"PUSH_REJECTED","detail":"POLICY","ref":"refs/TEST-secret"}""", """
                    {"event":"failed","cause":"PERMITTED_HEAD_UNAVAILABLE","detail":"TEST-secret"}""");
            fixture.finalization = Finalization.faulted("TEST-secret");
            fixture.worker.publish(fixture.permit);
            RunResult.RunFailed result = assertInstanceOf(RunResult.RunFailed.class, fixture.terminal);
            assertEquals("PUSH_REJECTED", result.cause());
            assertEquals("POLICY", result.detail());
            assertEquals(fixture.ready.tokenUsage(), result.tokenUsage());
            assertFalse(result.retryable());
            assertFalse(new ObjectMapper().writeValueAsString(fixture.reported).contains("TEST-secret"));
        } finally {
            fixture.close();
        }
    }

    @Test void sanitizedFailuresKeepTheStackWithoutRemoteDiagnostics() {
        var failure = new IllegalStateException("TEST-secret", new Exception("TEST-nested"));
        failure.addSuppressed(new Exception("TEST-suppressed"));
        var safe = SafeFailure.of(failure);
        assertEquals(IllegalStateException.class.getName(), safe.getMessage());
        assertArrayEquals(failure.getStackTrace(), safe.getStackTrace());
        assertNull(safe.getCause());
        assertEquals(0, safe.getSuppressed().length);
    }

    @Test
    void malformedOutputAndLegacyDiagnosticsStayOutOfLogsAndDetails() {
        Logger log = Logger.getLogger(PublisherOutcome.class.getName());
        Level original = log.getLevel();
        ByteArrayOutputStream capture = new ByteArrayOutputStream();
        StreamHandler handler = new StreamHandler(capture, new SimpleFormatter());
        handler.setLevel(Level.ALL);
        log.addHandler(handler);
        log.setLevel(Level.ALL);
        try {
            PublisherOutcome outcome = new PublisherOutcome();
            outcome.accept("TESTsecret");
            outcome.accept("""
                    {"event":"failed","cause":"PUSH_REJECTED","detail":"refs/TESTsecret"}""");
            assertEquals("UNKNOWN", outcome.failureDetail());
            handler.flush();
            assertFalse(capture.toString().contains("TESTsecret"));
        } finally {
            log.removeHandler(handler);
            log.setLevel(original);
            handler.close();
        }
    }
}
