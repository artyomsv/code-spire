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
import dev.codespire.runtime.ModelProxyLogParser;
import dev.codespire.runtime.ModelProxyReport;
import dev.codespire.runtime.RunHandle;
import dev.codespire.secrets.SecretScrub;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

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

    private static final String CONFIRMED = "spire-model POST " + ROUTE + " -> 400 error="
            + "185745dea98dbd14b503f9565dd9c1207127019cd4801191daaa24b35888cac8";
    private ModelProxyReport proxy = ModelProxyLogParser.parse(List.of(CONFIRMED));

    enum Trust { TRUSTED, FORK }
    enum Output { SPOKE, SILENT }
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

    private RunResult.RunFailed review(ReviewRunBinding.Kind kind, Trust trust) {
        RunCommand.ExecuteUntrustedReviewRun base = ReadOnlyRunLauncherTest.fork();
        ReviewRunBinding binding = new ReviewRunBinding("TEST-review", kind, 7, base.review().commit(), "TEST-slot", 1);
        RunCommand.ExecuteRun execution = base.execution().paidWith(PAYER);
        RunResult result = trust == Trust.FORK
                ? launcher.launchUntrustedReview(new RunCommand.ExecuteUntrustedReviewRun(base.runId(), execution,
                        binding, base.inputs(), base.pullRef()), IGNORING)
                : launcher.launchReview(new RunCommand.ExecuteReviewRun(base.runId(), execution, binding, base.inputs()),
                        IGNORING);
        return assertInstanceOf(RunResult.RunFailed.class, result);
    }

    @ParameterizedTest
    @CsvSource({"REVIEW,TRUSTED", "REVIEW,FORK", "RECONCILE,TRUSTED", "RECONCILE,FORK"})
    void reviewRefusalsKeepUsageAndScrubTheSessionInBothPlaces(ReviewRunBinding.Kind kind, Trust trust) {
        RunResult.RunFailed failed = review(kind, trust);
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
        RunResult.RunFailed failed = review(ReviewRunBinding.Kind.REVIEW, Trust.TRUSTED);
        assertEquals("PROMPT_SAFETY_REFUSED", failed.cause());
        assertFalse(failed.retryable());
        assertTrue(failed.detail().contains("exit 1, no output"));
    }

    @Test
    void agentWrittenErrorNeedsIndependentConfirmationOnTheLastModelCall() {
        proxy = ModelProxyReport.NONE;
        ordinaryFailure(review(ReviewRunBinding.Kind.REVIEW, Trust.TRUSTED), Output.SPOKE);
        proxy = ModelProxyLogParser.parse(List.of(CONFIRMED.replace(ROUTE, "/TEST/account")));
        ordinaryFailure(review(ReviewRunBinding.Kind.REVIEW, Trust.FORK), Output.SPOKE);
        proxy = ModelProxyLogParser.parse(List.of(CONFIRMED, "spire-model POST " + ROUTE + " -> 200"));
        ordinaryFailure(review(ReviewRunBinding.Kind.RECONCILE, Trust.TRUSTED), Output.SPOKE);
        proxy = ModelProxyLogParser.parse(List.of(CONFIRMED.replace("185745", "aaaaaa")));
        ordinaryFailure(review(ReviewRunBinding.Kind.RECONCILE, Trust.FORK), Output.SPOKE);
    }

    @Test
    void anUnconfirmedRefusalCannotRestartAsANoResponseFailure() {
        proxy = ModelProxyReport.NONE;
        runtime.agentLines = List.of(ERROR);
        RunResult.RunFailed failed = review(ReviewRunBinding.Kind.REVIEW, Trust.TRUSTED);
        assertEquals("HARNESS_EXIT_NONZERO", failed.cause());
        assertFalse(failed.retryable());
        runtime.agentLines = List.of(ERROR.replace(REFUSAL, "TEST unrelated"));
        ordinaryFailure(review(ReviewRunBinding.Kind.REVIEW, Trust.TRUSTED), Output.SILENT);
    }

    @Test
    void anotherExitAfterOutputRemainsAnAgentFailure() {
        runtime.agentLines = List.of(OUTPUT, ERROR.replace(REFUSAL, "Invalid prompt: too long"));
        ordinaryFailure(review(ReviewRunBinding.Kind.REVIEW, Trust.TRUSTED), Output.SPOKE);
    }

    @ParameterizedTest
    @EnumSource(Output.class)
    void otherRunsKeepTheirOriginalExitAndRetryDecision(Output output) {
        runtime.agentLines = output == Output.SPOKE ? List.of(OUTPUT, ERROR) : List.of(ERROR);
        RunCommand.ExecuteRun build = RunLauncherTest.COMMAND;
        ordinaryFailure(launcher.launch(build, IGNORING), output);
        ordinaryFailure(launcher.launch(build.onExistingBranch("main"), IGNORING), output); // /fix
        ordinaryFailure(launcher.launchHeld(HeldRunLauncherTest.COMMAND, IGNORING, unit -> {}), output);
        ordinaryFailure(launcher.launchReadOnly(ReadOnlyRunLauncherTest.DRAFT, IGNORING), output);
        ordinaryFailure(review(ReviewRunBinding.Kind.FOLLOWUP, Trust.TRUSTED), output);
        ordinaryFailure(review(ReviewRunBinding.Kind.FOLLOWUP, Trust.FORK), output);
    }

    private static void ordinaryFailure(RunResult result, Output output) {
        RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class, result);
        assertEquals(output == Output.SPOKE ? "HARNESS_EXIT_NONZERO" : "NO_MODEL_RESPONSE", failed.cause());
        assertEquals(output == Output.SPOKE ? RunFailureCause.AGENT_FAILED : RunFailureCause.MODEL_UNAVAILABLE,
                RunFailureCause.of(failed.cause()));
        assertEquals(output == Output.SILENT, failed.retryable());
    }

    @Test
    void proxyAndEgressStillTakePrecedence() {
        runtime.egress = List.of(new EgressAttempt("TEST-blocked.example.test", 443, false));
        proxy = new ModelProxyReport(1, Map.of(ROUTE, 1), List.of());
        assertEquals("CREDENTIAL_REJECTED", review(ReviewRunBinding.Kind.REVIEW, Trust.TRUSTED).cause());
        proxy = new ModelProxyReport(1, Map.of(), List.of(), Map.of(ROUTE, 1), null);
        assertEquals("CREDENTIAL_RATE_LIMITED", review(ReviewRunBinding.Kind.REVIEW, Trust.TRUSTED).cause());
        proxy = ModelProxyReport.NONE;
        assertEquals("BLOCKED_EGRESS", review(ReviewRunBinding.Kind.REVIEW, Trust.TRUSTED).cause());
    }
}
