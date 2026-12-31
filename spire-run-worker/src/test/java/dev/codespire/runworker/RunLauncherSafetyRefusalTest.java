package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.review.ReviewRunBinding;
import dev.codespire.contract.work.HarnessPayer;
import dev.codespire.harness.HarnessAdapter;
import dev.codespire.harness.codex.CodexAdapter;
import dev.codespire.runtime.EgressAttempt;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.ModelProxyReport;
import dev.codespire.runtime.RunHandle;
import dev.codespire.secrets.SecretScrub;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static dev.codespire.runworker.RunObserver.IGNORING;
import static org.junit.jupiter.api.Assertions.*;

/** Real adapter, event fold and result shaping, with only the unit and its streams supplied by the fixture. */
class RunLauncherSafetyRefusalTest {
    private static final String REFUSAL = "Invalid prompt: your prompt was flagged as potentially violating our "
            + "usage policy. Please try again with a different prompt";
    private static final String ERROR = "{\"type\":\"error\",\"message\":\"" + REFUSAL + "\"}";
    private static final String OUTPUT = """
            {"type":"item.completed","item":{"type":"agent_message","text":"TEST answer"}}""";
    private static final String ROUTE = "/TEST/model";
    private static final HarnessPayer PAYER = new HarnessPayer("TEST-member", 3);

    private ModelProxyReport proxy = ModelProxyReport.NONE;
    private final HeldRunLauncherTest.HeldRuntime runtime = new HeldRunLauncherTest.HeldRuntime() {
        @Override public ModelProxyReport modelProxyOf(RunHandle handle) {
            return proxy;
        }
    };
    private final RunLauncher launcher = RunLauncherTest.launcher(runtime, new CodexAdapter());

    @BeforeEach
    void refused() {
        launcher.builder = new RunUnitBuilder() {
            @Override BuiltUnit built(RunCommand.ExecuteRun command, RunCommand wrapper, HarnessAdapter adapter) {
                return new BuiltUnit(null, Set.of(ROUTE));
            }
        };
        runtime.finalization = Finalization.salvaged(1, "exited");
        runtime.agentLines = List.of("""
                {"type":"thread.started","thread_id":"%s"}""".formatted(RunLauncherTest.MODEL_KEY),
                OUTPUT, """
                {"type":"turn.completed","usage":{"input_tokens":7}}""", ERROR);
    }

    @AfterEach
    void stop() {
        launcher.stopStreams();
    }

    private RunResult.RunFailed review(ReviewRunBinding.Kind kind, boolean fork) {
        var base = ReadOnlyRunLauncherTest.fork();
        var binding = new ReviewRunBinding("TEST-review", kind, 7, base.review().commit(), "TEST-slot", 1);
        var execution = base.execution().paidWith(PAYER);
        RunResult result = fork
                ? launcher.launchUntrustedReview(new RunCommand.ExecuteUntrustedReviewRun(base.runId(), execution,
                        binding, base.inputs(), base.pullRef()), IGNORING)
                : launcher.launchReview(new RunCommand.ExecuteReviewRun(base.runId(), execution, binding, base.inputs()),
                        IGNORING);
        return assertInstanceOf(RunResult.RunFailed.class, result);
    }

    @ParameterizedTest
    @CsvSource({"REVIEW,false", "REVIEW,true", "RECONCILE,false", "RECONCILE,true"})
    void reviewRefusalsKeepUsageAndScrubTheSessionInBothPlaces(ReviewRunBinding.Kind kind, boolean fork) {
        var failed = review(kind, fork);
        assertEquals("PROMPT_SAFETY_REFUSED", failed.cause());
        assertFalse(failed.retryable());
        assertEquals(PAYER, failed.payer());
        assertEquals(7L, failed.tokenUsage().get("INPUT"));
        assertNull(failed.facts().code());
        assertEquals(REFUSAL, failed.facts().message());
        assertEquals(SecretScrub.REDACTED, failed.facts().sessionId());
        assertTrue(failed.detail().contains(REFUSAL));
        assertTrue(failed.detail().contains(SecretScrub.REDACTED));
        assertFalse(failed.detail().contains(RunLauncherTest.MODEL_KEY));
    }

    @Test
    void aReviewRefusedBeforeOutputAlsoNamesTheRefusal() {
        runtime.agentLines = List.of(ERROR);
        var failed = review(ReviewRunBinding.Kind.REVIEW, false);
        assertEquals("PROMPT_SAFETY_REFUSED", failed.cause());
        assertFalse(failed.retryable());
        assertTrue(failed.detail().contains("exit 1, no output"));
    }

    @Test
    void anotherExitAfterOutputRemainsAnAgentFailure() {
        runtime.agentLines = List.of(OUTPUT, ERROR.replace(REFUSAL, "Invalid prompt: too long"));
        ordinaryFailure(review(ReviewRunBinding.Kind.REVIEW, false), true);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void otherRunsKeepTheirOriginalExitAndRetryDecision(boolean spoke) {
        runtime.agentLines = spoke ? List.of(OUTPUT, ERROR) : List.of(ERROR);
        var build = RunLauncherTest.COMMAND;
        ordinaryFailure(launcher.launch(build, IGNORING), spoke);
        ordinaryFailure(launcher.launch(build.onExistingBranch("main"), IGNORING), spoke); // /fix
        ordinaryFailure(launcher.launchHeld(HeldRunLauncherTest.COMMAND, IGNORING, unit -> {}), spoke);
        ordinaryFailure(launcher.launchReadOnly(ReadOnlyRunLauncherTest.DRAFT, IGNORING), spoke);
        ordinaryFailure(review(ReviewRunBinding.Kind.FOLLOWUP, false), spoke);
        ordinaryFailure(review(ReviewRunBinding.Kind.FOLLOWUP, true), spoke);
    }

    private static void ordinaryFailure(RunResult result, boolean spoke) {
        var failed = assertInstanceOf(RunResult.RunFailed.class, result);
        assertEquals(spoke ? "HARNESS_EXIT_NONZERO" : "NO_MODEL_RESPONSE", failed.cause());
        assertEquals(spoke ? RunFailureCause.AGENT_FAILED : RunFailureCause.MODEL_UNAVAILABLE,
                RunFailureCause.of(failed.cause()));
        assertEquals(!spoke, failed.retryable());
    }

    @Test
    void proxyAndEgressStillTakePrecedence() {
        runtime.egress = List.of(new EgressAttempt("TEST-blocked.example.test", 443, false));
        proxy = new ModelProxyReport(1, Map.of(ROUTE, 1), List.of());
        assertEquals("CREDENTIAL_REJECTED", review(ReviewRunBinding.Kind.REVIEW, false).cause());
        proxy = new ModelProxyReport(1, Map.of(), List.of(), Map.of(ROUTE, 1), null);
        assertEquals("CREDENTIAL_RATE_LIMITED", review(ReviewRunBinding.Kind.REVIEW, false).cause());
        proxy = ModelProxyReport.NONE;
        assertEquals("BLOCKED_EGRESS", review(ReviewRunBinding.Kind.REVIEW, false).cause());
    }
}
