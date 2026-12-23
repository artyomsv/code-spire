package dev.codespire.arch;

import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The reference agent entrypoint hands the step summary over before it shows a bundle (artyomsv/code-spire#694).
 *
 * <p>A publisher beside the agent reads the summary as soon as it refuses a bundle, and never waits for {@code DONE}. A
 * summary copied only at the end was missing then, and the operator was not told what the agent had left.
 */
class AgentSummaryPrecedesItsBundleTest {

    private static final String ENTRYPOINT = "deploy/agent/spire-agent-entrypoint.sh";

    @Test
    void theSummaryIsCopiedBeforeTheBundleGetsItsName() throws IOException {
        String script = RootBuild.read(ENTRYPOINT).replace("\r\n", "\n");
        int start = script.indexOf("\ncheckpoint() {");
        assertTrue(start >= 0, ENTRYPOINT + " has no checkpoint function");
        String checkpoint = script.substring(start, script.indexOf("\n}\n", start));

        int summary = checkpoint.indexOf("\n    hand_over_step_summary\n");
        int bundle = checkpoint.indexOf("mv \"$bundle_tmp\"");

        assertTrue(summary >= 0 && summary < bundle, ENTRYPOINT + " shows a bundle before the step summary that explains it");
    }
}
