package dev.codespire.runworker;

import dev.codespire.contract.event.RunResult;
import dev.codespire.harness.codex.CodexAdapter;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/** What a run on an API key comes back as when no model proxy would hold the key: the real builder, a counting runtime. */
class RunLauncherApiKeyTest extends ModelProxyUnitFixture {

    /** A runtime that counts the units it is asked to create. */
    private static final class CountingRuntime extends RunLauncherTest.FakeRuntime {

        private int created;

        @Override
        public RunHandle create(RunUnitSpec spec) {
            created++;
            return super.create(spec);
        }
    }

    /** The orchestrator and the run page read this exact detail, so its form is pinned here. */
    @Test
    void anUnproxiedApiKeyFailsBadCommandBeforeAnyContainer() {
        CountingRuntime runtime = new CountingRuntime();
        RunLauncher launcher = RunLauncherTest.launcher(runtime, new CodexAdapter());
        launcher.builder = proxying(CredentialProxyMode.REVIEWS, EgressPolicy.Mode.REPORT);

        RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class,
                launcher.launch(reviewExecution(HARNESS_KEY), RunObserver.IGNORING));

        assertEquals("BAD_COMMAND", failed.cause());
        assertEquals("IllegalStateException: credential_proxy_required", failed.detail());
        assertEquals(0, runtime.created, "no unit is created for a run whose agent would hold an API key");
    }
}
