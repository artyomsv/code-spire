package dev.codespire.harness.codex;

import dev.codespire.harness.HarnessInvocation;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a run switches off, through the command line the adapter builds. */
class CodexExtraCallsTest {

    private static final String EVERY_RUN = " -c features.plugins=false -c analytics.enabled=false";

    /**
     * Plugins call github.com, api.github.com and chatgpt.com, and analytics calls ab.chatgpt.com: measured on the dev
     * stack on 2026-11-01 (spec "After step 2"). A run needs neither, so both are off before the workspace flag.
     */
    @Test
    void aKeyRunSwitchesOffPluginsAndAnalyticsOnly() {
        HarnessInvocation key = paidWith(HarnessInvocation.CREDENTIAL);

        assertEquals(EVERY_RUN, CodexExtraCalls.off(key));
        assertTrue(script(key).contains(EVERY_RUN + " -C "), script(key));
    }

    /** A seat also calls the apps endpoints and, since codex-cli 0.180.0, its feature gates; a key run never did. */
    @Test
    void aSeatRunAlsoSwitchesOffAppsAndFeatureGates() {
        HarnessInvocation seat = paidWith(HarnessInvocation.SIGN_IN);
        String expected = EVERY_RUN + " -c features.apps=false -c features.statsig_gates=false";

        assertEquals(expected, CodexExtraCalls.off(seat));
        assertTrue(script(seat).contains(expected + " -C "), script(seat));
    }

    private static HarnessInvocation paidWith(String credentialName) {
        return new HarnessInvocation("run_abc", "fix the bug", "/workspace", "gpt-5.6",
                Map.of(credentialName, "TEST-credential"), Duration.ofMinutes(30));
    }

    private static String script(HarnessInvocation invocation) {
        return new CodexAdapter().command(invocation).getLast();
    }
}
