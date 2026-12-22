package dev.codespire.runworker;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.MachineAccountCredential;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.review.HarnessReviewInputs;
import dev.codespire.contract.review.ReviewRunBinding;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.harness.codex.CodexAdapter;
import dev.codespire.runtime.RunUnitSpec;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * A review run's init clones shallow ({@code SPIRE_CLONE_DEPTH}, read by CloneMain); a build never does, because it
 * pushes, and a land fix merges, from its clone.
 */
class RunUnitBuilderCloneDepthTest {

    private static final String RUN_ID = "run::github:TEST-work/app:review-7-aaaaaaaaaaaa-0123abcd:1";

    private static final String BUILD_RUN_ID = "run::github:TEST-work/app:TEST-build:1";

    private final ObjectMapper mapper = new ObjectMapper();

    private final EncryptionService encryption = new EncryptionService(EncryptionService.generateKeysetBase64());

    private final RunUnitBuilder builder = new RunUnitBuilder();

    RunUnitBuilderCloneDepthTest() {
        builder.credentials = new Credentials();
        builder.credentials.encryption = encryption;
        builder.credentials.mapper = mapper;
        builder.enterprise = RunLauncherTest.noCorporateEnvironment();
        builder.publisherImage = "TEST-publisher";
        builder.maxWallClockSeconds = 3600;
        builder.egressMode = dev.codespire.runtime.EgressPolicy.Mode.OFF;
        builder.runtime = new RunLauncherTest.FakeRuntime();
    }

    private RunCommand.ExecuteRun execution(String runId, String branch) throws Exception {
        String scm = encryption.encryptString(mapper.writeValueAsString(
                new MachineAccountCredential("TEST-bot", "TEST-reviewer-secret")), RunCommand.scmCredentialAad(runId));
        return new RunCommand.ExecuteRun(runId, new RepoRef("TEST-work", "app"),
                "https://forge.example.test/TEST-work/app.git", branch, "a".repeat(40), branch,
                "TEST-review the pull request", "codex", "TEST-model", "TEST-image", List.of(), 60, scm, null);
    }

    /** A review as the dispatch sends it: the pull request's target branch as its protected branch. */
    private RunCommand.ExecuteRun review() throws Exception {
        RunCommand.ExecuteRun plain = execution(RUN_ID, "TEST-source");
        return new RunCommand.ExecuteRun(plain.runId(), plain.repo(), plain.remoteUri(), plain.baseBranch(),
                plain.baseCommit(), plain.branch(), plain.prompt(), plain.harness(), plain.model(), plain.agentImage(),
                plain.protectedPaths(), plain.maxWallClockSeconds(), plain.scmCredential(), plain.harnessCredential(),
                false, "TEST-main");
    }

    private RunUnitSpec reviewUnit() throws Exception {
        RunCommand.ExecuteReviewRun review = new RunCommand.ExecuteReviewRun(RUN_ID, review(),
                new ReviewRunBinding("TEST-review", ReviewRunBinding.Kind.REVIEW, 7, "a".repeat(40), "TEST-slot", 1),
                HarnessReviewInputs.NONE);
        return builder.builtReview(review, new CodexAdapter()).unit();
    }

    @Test
    void aReviewRunsInitIsToldTheConfiguredDepthAndItsAgentIsNot() throws Exception {
        RunUnitSpec unit = reviewUnit();

        assertEquals("100", unit.init().environment().get("SPIRE_CLONE_DEPTH"));
        assertFalse(unit.agent().environment().containsKey("SPIRE_CLONE_DEPTH"));
    }

    /** 0 is the operator's way back to the whole history, should a shallow clone ever misread a repository. */
    @Test
    void aDepthOfZeroClonesTheWholeHistory() throws Exception {
        builder.reviewCloneDepth = 0;

        assertFalse(reviewUnit().init().environment().containsKey("SPIRE_CLONE_DEPTH"));
    }

    @Test
    void aBuildClonesTheWholeHistory() throws Exception {
        RunUnitSpec build = builder.builtRun(execution(BUILD_RUN_ID, "spire/TEST-build"), new CodexAdapter()).unit();

        assertFalse(build.init().environment().containsKey("SPIRE_CLONE_DEPTH"));
    }
}
