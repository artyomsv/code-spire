package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.event.RunFailureFacts;
import dev.codespire.contract.event.RunResult;
import dev.codespire.harness.FailureCause;
import dev.codespire.harness.ReportedFailure;
import dev.codespire.harness.RunEventSummary;
import dev.codespire.harness.TerminalOutcome;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.ModelProxyReport;
import dev.codespire.runtime.RunHandle;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** A failed run says what the harness reported, and whether it pushed, in parts and not only in one joined line. */
class RunFailureFactsTest {

    private static final String MODEL_CALL = "/TEST/model";

    private final RunLauncherTest.FakeRuntime runtime = new RunLauncherTest.FakeRuntime() {
        @Override
        public ModelProxyReport modelProxyOf(RunHandle handle) {
            return report;
        }
    };

    private ModelProxyReport report = ModelProxyReport.NONE;

    private ReportedFailure reported = ReportedFailure.NONE;

    private String detail = "TEST exit";

    private final RunLauncher launcher = RunLauncherTest.launcher(runtime, new RunLauncherTest.FakeAdapter() {
        @Override
        public TerminalOutcome classify(int exitCode, RunEventSummary seen) {
            return exitCode == 0 ? TerminalOutcome.success("ok")
                    : TerminalOutcome.failure(FailureCause.NO_MODEL_RESPONSE, detail, reported);
        }

        @Override
        public ReportedFailure reported(RunEventSummary seen) {
            return reported;
        }
    });

    private RunResult.RunFailed failed() {
        return failedAs(Finalization.salvaged(1, "exited 1"));
    }

    private RunResult.RunFailed failedAs(Finalization finalization) {
        runtime.finalization = finalization;
        return assertInstanceOf(RunResult.RunFailed.class,
                launcher.launch(RunLauncherTest.COMMAND, RunObserver.IGNORING));
    }

    @Test
    void whatTheHarnessReportedAndTheRequestTravelInParts() {
        LauncherBuilderFakes.building(launcher, RunLauncherModelProxyTest.directUnit(), Set.of(MODEL_CALL));
        report = new ModelProxyReport(1, Map.of(), List.of(), Map.of(), null,
                List.of(new ModelProxyReport.RequestId(MODEL_CALL, "TEST-req_1")));
        reported = new ReportedFailure("TEST_code", "TEST message", "TEST-session");

        RunFailureFacts facts = failed().facts();

        assertEquals(new RunFailureFacts("TEST_code", "TEST message", "TEST-session", "TEST-req_1", null), facts);
    }

    /** Each part takes the way of the detail: no credential of the run may leave the worker in any of them. */
    @Test
    void noPartCarriesACredential() {
        String key = RunLauncherTest.MODEL_KEY;
        reported = new ReportedFailure("TEST " + key, "TEST " + RunLauncherTest.WRITE_SECRET + " end", key);

        RunFailureFacts facts = failed().facts();

        assertFalse(facts.toString().contains(key), facts.toString());
        assertFalse(facts.toString().contains(RunLauncherTest.WRITE_SECRET), facts.toString());
        assertTrue(facts.message().startsWith("TEST ") && facts.message().endsWith(" end"), facts.message());
    }

    /** A credential broken up by a control character is joined before it is looked for, never after. */
    @Test
    void aCredentialSplitByAControlCharacterIsFoundToo() {
        String key = RunLauncherTest.MODEL_KEY;
        reported = new ReportedFailure("", key.substring(0, 8) + "\u0007" + key.substring(8), "");

        assertFalse(failed().facts().message().contains(key));
    }

    /** The scrub is before the cut: a credential that the cut would divide is gone as a whole. */
    @Test
    void aCredentialAtTheCutLeavesNoHalf() {
        String key = RunLauncherTest.MODEL_KEY;
        reported = new ReportedFailure("", "x".repeat(RunFailureFacts.MAX_MESSAGE_CHARS - 10) + key + "y".repeat(500), "");

        String message = failed().facts().message();

        assertEquals(RunFailureFacts.MAX_MESSAGE_CHARS, message.length());
        assertFalse(message.contains(key.substring(0, 6)), message);
    }

    @Test
    void aFailureWithNothingReportedStaysAsItWas() {
        RunFailures failures = launcher.failures;
        RunResult.RunFailed plain = failures.of(RunLauncherTest.COMMAND, "AGENT_FAILED", "TEST");

        assertSame(plain, failures.reported(RunLauncherTest.COMMAND, plain, new FailureReport(ReportedFailure.NONE, "")));
    }

    /** The vendor's id is text from outside too: one that repeats the key it was sent is not kept as it came. */
    @Test
    void aRequestIdThatRepeatsTheKeyIsRedacted() {
        RunFailures failures = launcher.failures;
        RunResult.RunFailed plain = failures.of(RunLauncherTest.COMMAND, "AGENT_FAILED", "TEST");

        String requestId = failures.reported(RunLauncherTest.COMMAND, plain,
                new FailureReport(ReportedFailure.NONE, "TEST-" + RunLauncherTest.MODEL_KEY)).facts().requestId();

        assertEquals("TEST-[redacted]", requestId);
    }

    /** What the parts lose the joined detail loses too, since both are stored and shown. */
    @Test
    void anAddressAndALinksQueryAreInNoPartAndNotInTheDetail() {
        detail = "exit 1; TEST-person@example.invalid https://TEST.example.invalid/a?sig=TEST1";
        reported = new ReportedFailure("TEST_code", detail, "");

        RunResult.RunFailed failed = failed();

        for (String text : List.of(failed.detail(), failed.facts().message())) {
            assertFalse(text.contains("TEST-person"), text);
            assertFalse(text.contains("sig="), text);
            assertTrue(text.contains("https://TEST.example.invalid/a"), text);
        }
    }

    /** The clock ended the run, and what the harness had said by then is the only word of why. */
    @Test
    void aRunThatWasStoppedKeepsWhatTheHarnessReported() {
        reported = new ReportedFailure("TEST_code", "TEST message", "TEST-session");

        RunFailureFacts facts = failedAs(Finalization.overran("TEST overran")).facts();

        assertEquals("TEST_code", facts.code());
        assertEquals("TEST-session", facts.sessionId());
    }

    /** A publisher beside its agent that said nothing: its log may be lost, so nobody may read "nothing was pushed". */
    @Test
    void aSilentPublisherLeavesThePushUnknown() {
        assertNull(failed().facts().pushed());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"event\":\"nothing_to_publish\"}",
        "{\"event\":\"failed\",\"cause\":\"PUSH_REJECTED\",\"detail\":\"TEST\",\"pushedBefore\":false}"})
    void aPublisherThatSaysItsEndSettlesThatNothingWasPushed(String line) {
        runtime.publisherLines = List.of(line);

        assertEquals(false, failed().facts().pushed());
    }

    /** The forge can have taken the push before the connection went, so this is not a "no". */
    @ParameterizedTest
    @ValueSource(strings = {"PUSH_TRANSPORT_FAILED", "PUBLISHER_FAILED"})
    void aPushWhoseEndWasNotSeenIsUnknown(String cause) {
        runtime.publisherLines = List.of("{\"event\":\"failed\",\"cause\":\"" + cause
                + "\",\"detail\":\"TEST\",\"pushedBefore\":false}");

        assertNull(failed().facts().pushed());
    }
}
