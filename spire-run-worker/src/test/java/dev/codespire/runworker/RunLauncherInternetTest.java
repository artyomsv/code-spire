package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunResult;
import dev.codespire.harness.HarnessAdapter;
import dev.codespire.runtime.EgressAttempt;
import dev.codespire.runtime.Finalization;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/** A site refused under the repository's internet setting is recorded as the agent's own, and never explains a failure. */
class RunLauncherInternetTest {

    private static final String SITE = "other.example.test";

    private static final String VENDOR = "api.example.test";

    private final RunLauncherModelProxyTest.ProxiedRuntime runtime = new RunLauncherModelProxyTest.ProxiedRuntime();

    private final RunLauncher launcher = RunLauncherModelProxyTest.launcher(runtime);

    @BeforeEach
    void anAgentThatFailed() {
        runtime.finalization = Finalization.salvaged(1, "exited 1");
    }

    /** The launcher's builder answering a unit with no model proxy, whose one proxy serves {@code harnessHosts}. */
    private void building(Set<String> harnessHosts) {
        launcher.builder = new RunUnitBuilder() {
            @Override
            BuiltUnit builtRun(RunCommand.ExecuteRun command, HarnessAdapter adapter) {
                return new BuiltUnit(RunLauncherModelProxyTest.directUnit(), Set.of(), harnessHosts);
            }
        };
    }

    private RunResult.RunFailed failed() {
        return assertInstanceOf(RunResult.RunFailed.class,
                launcher.launch(RunLauncherModelProxyTest.command(), RunObserver.IGNORING));
    }

    private static List<RunResult.EgressAttempt> refusedByTheSetting() {
        return List.of(new RunResult.EgressAttempt(SITE, 443, false, false, RunResult.EgressAttempt.WEB));
    }

    @Test
    void onOneProxyAnUnlistedSiteIsNotTheCause() {
        building(Set.of(VENDOR));
        runtime.egress = List.of(new EgressAttempt(SITE, 443, false));

        RunResult.RunFailed failed = failed();

        assertNotEquals(RunFailureCause.BLOCKED_EGRESS.name(), failed.cause());
        assertEquals(refusedByTheSetting(), failed.egress());
    }

    @Test
    void aWebProxysRefusalIsNotTheCause() {
        building(null);
        runtime.egress = List.of(new EgressAttempt(SITE, 443, false).from(EgressAttempt.Source.WEB));

        RunResult.RunFailed failed = failed();

        assertNotEquals(RunFailureCause.BLOCKED_EGRESS.name(), failed.cause());
        assertEquals(refusedByTheSetting(), failed.egress());
    }

    @Test
    void aFailedSalvageRecordsTheSiteTheSameWay() {
        building(Set.of(VENDOR));
        runtime.salvageFails = new IllegalStateException("TEST-salvage");
        runtime.egress = List.of(new EgressAttempt(SITE, 443, false));

        assertEquals(refusedByTheSetting(), failed().egress());
    }

    /** The harness's own host still does, with the same setting. */
    @Test
    void theModelsRefusedHostIsTheCause() {
        building(Set.of(VENDOR));
        runtime.egress = List.of(new EgressAttempt(VENDOR, 443, false));

        assertEquals(RunFailureCause.BLOCKED_EGRESS.name(), failed().cause());
    }
}
