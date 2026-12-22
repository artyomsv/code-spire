package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.RunUnitSpec;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Where a specification or plan run's credentials are: behind the model proxy in mode ALL, which Kubernetes needs. */
class RunUnitBuilderDraftProxyTest extends ModelProxyUnitFixture {

    private final RecordingCodex arm = new RecordingCodex();

    private RunUnitSpec unit(CredentialProxyMode mode) {
        RunCommand.ExecuteRun execution = new RunCommand.ExecuteRun(RUN_ID, new RepoRef("acme", "app"),
                "https://github.com/acme/app.git", "main", "abc1234", DRAFT_BRANCH, "TEST-write the specification",
                "codex", "gpt-5.6", "spire-agent-codex:1", List.of(), 3600, packedScm(SCM_LOGIN, SCM_TOKEN),
                encryption.encryptString(HARNESS_KEY, RunCommand.harnessCredentialAad(RUN_ID)));
        return proxying(mode, EgressPolicy.Mode.ENFORCE).builtReadOnly(draft(execution), arm).unit();
    }

    @Test
    void inModeAllTheModelProxyHoldsTheKeyAndTheAgentNeverDoes() {
        RunUnitSpec unit = unit(CredentialProxyMode.ALL);

        assertNotNull(unit.modelProxy());
        assertTrue(unit.modelProxy().environment().containsValue(HARNESS_KEY));
        assertTheAgentNeverHolds(HARNESS_KEY, unit, arm);
    }

    @Test
    void inModeAllOnlyInitHoldsTheGitToken() {
        RunUnitSpec unit = unit(CredentialProxyMode.ALL);

        assertTrue(unit.init().environment().containsValue(SCM_TOKEN), "guards the guard: the clone has it");
        for (ContainerSpec container : List.of(unit.agent(), unit.publisher(), unit.modelProxy())) {
            assertFalse(unit.environmentFor(container).values().stream().anyMatch(value -> value.contains(SCM_TOKEN)),
                    container.image() + " holds the git token");
        }
    }

    /** Mode REVIEWS leaves a draft unproxied, and its agent reads a ticket a stranger may have written. */
    @Test
    void inModeReviewsADraftOnAnApiKeyIsRefused() {
        IllegalStateException refused =
                assertThrows(IllegalStateException.class, () -> unit(CredentialProxyMode.REVIEWS));

        assertEquals(RunUnitBuilder.PROXY_REQUIRED, refused.getMessage());
    }
}
