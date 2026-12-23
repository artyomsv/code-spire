package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.harness.codex.CodexAdapter;
import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.RunUnitSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The model proxy (harness reviews step 3) as the builder places it: which units get one, what it is handed, and that
 * neither the agent nor the arm ever holds the real credential.
 */
class RunUnitBuilderModelProxyTest extends ModelProxyUnitFixture {

    @Test
    void aReviewRunIsProxied() {
        RecordingCodex arm = new RecordingCodex();
        RunUnitSpec unit = proxying(CredentialProxyMode.REVIEWS, EgressPolicy.Mode.REPORT)
                .builtReview(review(reviewExecution(HARNESS_KEY)), arm).unit();

        assertTrue(unit.modelProxy() != null, "a review unit has a model proxy");
        assertEquals(PROXY_IMAGE, unit.modelProxy().image());
        Map<String, String> proxy = unit.environmentFor(unit.modelProxy());
        assertEquals(HARNESS_KEY, proxy.get("SPIRE_MODEL_SECRET"));
        assertEquals("https://api.openai.com", proxy.get("SPIRE_MODEL_UPSTREAM"));
        assertEquals("BEARER", proxy.get("SPIRE_MODEL_INJECTION"));
        assertEquals("/v1/models,/v1/responses", proxy.get("SPIRE_MODEL_PATHS_EXACT"));
        assertFalse(proxy.containsKey(PLAINTEXT_FLAG), "the real credential never goes over plain HTTP");
        assertTrue(unit.modelProxy().mounts().isEmpty());
        assertTheAgentNeverHolds(HARNESS_KEY, unit, arm);
    }

    @Test
    void aSeatReviewRunHandsTheProxyOnlyTheTokenAndAccount() {
        String file = seatFile();
        RecordingCodex arm = new RecordingCodex();
        RunUnitSpec unit = proxying(CredentialProxyMode.REVIEWS, EgressPolicy.Mode.REPORT)
                .builtReview(review(reviewExecution(file).paidBySignIn()), arm).unit();

        Map<String, String> proxy = unit.environmentFor(unit.modelProxy());
        assertEquals(SEAT_ACCESS, proxy.get("SPIRE_MODEL_SECRET"));
        assertEquals(SEAT_ACCOUNT, proxy.get("SPIRE_MODEL_ACCOUNT"));
        assertEquals("CHATGPT_SEAT", proxy.get("SPIRE_MODEL_INJECTION"));
        assertEquals("https://chatgpt.com", proxy.get("SPIRE_MODEL_UPSTREAM"));
        for (ContainerSpec container : List.of(unit.init(), unit.agent(), unit.publisher(), unit.modelProxy())) {
            unit.environmentFor(container).forEach((name, value) -> {
                assertFalse(value.contains(SEAT_ID_TOKEN), name + " holds the id token and its email claims");
                assertFalse(value.equals(file), name + " holds the whole sign-in file");
            });
        }
        assertFalse(proxy.containsKey(PLAINTEXT_FLAG));
        assertTheAgentNeverHolds(SEAT_ACCESS, unit, arm);
        assertTheAgentNeverHolds(SEAT_ACCOUNT, unit, arm);
    }

    private static void assertRefused(String why, Executable built) {
        assertEquals("credential_proxy_required", assertThrows(IllegalStateException.class, built, why).getMessage(), why);
    }

    /** An API key is shared by every run it pays for, so no build may put it beside the code an agent runs. */
    @Test
    void anApiKeysBuildWithNoModelProxyIsRefused() {
        EgressPolicy.Mode report = EgressPolicy.Mode.REPORT;
        assertRefused("mode OFF", () -> proxying(CredentialProxyMode.OFF, report).builtRun(command(), new CodexAdapter()));
        assertRefused("mode REVIEWS",
                () -> proxying(CredentialProxyMode.REVIEWS, report).builtRun(command(), new CodexAdapter()));
        assertRefused("egress off", () -> proxying(CredentialProxyMode.ALL, EgressPolicy.Mode.OFF)
                .builtRun(command(), new CodexAdapter()));
        assertRefused("a harness with no route",
                () -> proxying(CredentialProxyMode.ALL, report).builtRun(command(), new RunLauncherTest.FakeAdapter()));
    }

    @Test
    void anApiKeysReviewWithNoModelProxyIsRefused() {
        assertRefused("mode OFF", () -> proxying(CredentialProxyMode.OFF, EgressPolicy.Mode.REPORT)
                .builtReview(review(reviewExecution(HARNESS_KEY)), new CodexAdapter()));
    }

    /** A seat is one person's and its agent never holds a refresh token, so its build still starts with no proxy. */
    @Test
    void aSeatsBuildInReviewsModeHasNoModelProxy() {
        String file = seatFile();
        RunUnitSpec unit = proxying(CredentialProxyMode.REVIEWS, EgressPolicy.Mode.REPORT)
                .builtRun(reviewExecution(file).paidBySignIn(), new CodexAdapter()).unit();

        assertNull(unit.modelProxy());
        assertEquals(file, unit.agent().environment().get("CODEX_SIGN_IN_FILE"));
        assertFalse(unit.agent().environment().containsKey("OPENAI_API_KEY"));
    }

    @Test
    void isProxiedInAllMode() {
        RecordingCodex arm = new RecordingCodex();
        RunUnitSpec unit = proxying(CredentialProxyMode.ALL, EgressPolicy.Mode.ENFORCE).builtRun(command(), arm).unit();

        assertEquals(HARNESS_KEY, unit.environmentFor(unit.modelProxy()).get("SPIRE_MODEL_SECRET"));
        assertTheAgentNeverHolds(HARNESS_KEY, unit, arm);
    }

    /** The hosts the harness declares for a key, which are not the ones it declares for a seat. */
    @Test
    void aKeysBuildReachesTheHostOfItsKey() {
        RunUnitSpec unit = proxying(CredentialProxyMode.ALL, EgressPolicy.Mode.ENFORCE)
                .builtRun(command(), new CodexAdapter()).unit();

        assertEquals(new EgressPolicy(EgressPolicy.Mode.ENFORCE, Set.of("api.openai.com")), unit.egress());
    }

    /** The model proxy reaches its vendor only through the egress proxy: with egress off nothing is proxied. */
    @Test
    void withEgressOffNoUnitIsProxied() {
        for (CredentialProxyMode mode : CredentialProxyMode.values()) {
            RunUnitBuilder builder = proxying(mode, EgressPolicy.Mode.OFF);
            RunCommand.ExecuteRun seat = reviewExecution(seatFile()).paidBySignIn();

            assertNull(builder.builtReview(review(seat), new CodexAdapter()).unit().modelProxy(), mode.name());
            assertNull(builder.builtRun(seat, new CodexAdapter()).unit().modelProxy(), mode.name());
            assertRefused(mode.name(),
                    () -> builder.builtReview(review(reviewExecution(HARNESS_KEY)), new CodexAdapter()));
        }
    }

    /** The harness module cannot see the runtime's constant, so the two spellings of the address are pinned here. */
    @Test
    void theHarnessAndTheRuntimeAgreeOnTheModelProxyAddress() {
        assertEquals(RunUnitSpec.MODEL_PROXY_ADDRESS, dev.codespire.harness.CredentialRoute.AGENT_FACING_ORIGIN);
    }

    private RunCommand.ExecuteRun command() {
        return new RunCommand.ExecuteRun(RUN_ID,
                new RepoRef("acme", "app"), "https://github.com/acme/app.git",
                "main", "abc1234", "spire/run_1",
                "fix the typo", "codex", "gpt-5.6", "spire-agent-codex:1",
                List.of("deploy/**"), 3600,
                packedScm(SCM_LOGIN, SCM_TOKEN),
                encryption.encryptString(HARNESS_KEY, RunCommand.harnessCredentialAad(RUN_ID)));
    }
}
