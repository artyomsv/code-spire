package dev.codespire.runworker;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.MachineAccountCredential;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.review.HarnessReviewInputs;
import dev.codespire.contract.review.ReviewRunBinding;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.work.WorkDraftBinding;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.harness.codex.CodexAdapter;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.RunUnitSpec;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A harness review run's unit (harness reviews, step 4): the read-only topology a draft has, with the review answer's
 * larger artifact cap handed to the publisher, and a draft's unit left as it was.
 */
class RunUnitBuilderReviewTest {

    private static final String RUN_ID = "run::github:TEST-work/app:review-7-aaaaaaaaaaaa-0123abcd:1";

    private static final String DRAFT_RUN_ID = "run::github:TEST-work/app:TEST-draft:1";

    private static final UUID ATTEMPT = UUID.fromString("00000000-0000-4000-8000-000000000005");

    private final ObjectMapper mapper = new ObjectMapper();

    private final EncryptionService encryption = new EncryptionService(EncryptionService.generateKeysetBase64());

    private final RunUnitBuilder builder = new RunUnitBuilder();

    RunUnitBuilderReviewTest() {
        builder.credentials = new Credentials();
        builder.credentials.encryption = encryption;
        builder.credentials.mapper = mapper;
        builder.enterprise = RunLauncherTest.noCorporateEnvironment();
        builder.publisherImage = "TEST-publisher";
        builder.maxWallClockSeconds = 3600;
        builder.egressMode = dev.codespire.runtime.EgressPolicy.Mode.OFF;
    }

    private RunCommand.ExecuteRun execution(String runId, String branch) throws Exception {
        return execution(runId, branch, "https://forge.example.test/TEST-work/app.git");
    }

    private RunCommand.ExecuteRun execution(String runId, String branch, String remote) throws Exception {
        String scm = encryption.encryptString(mapper.writeValueAsString(
                new MachineAccountCredential("TEST-bot", "TEST-reviewer-secret")), RunCommand.scmCredentialAad(runId));
        return new RunCommand.ExecuteRun(runId, new RepoRef("TEST-work", "app"),
                remote, branch, "a".repeat(40), branch,
                "TEST-review the pull request", "codex", "TEST-model", "TEST-image", List.of(), 60, scm, null);
    }

    private RunUnitSpec reviewUnit() throws Exception {
        return reviewUnit(execution(RUN_ID, "TEST-source"));
    }

    private RunUnitSpec reviewUnit(RunCommand.ExecuteRun execution) {
        return reviewUnit(execution, HarnessReviewInputs.NONE);
    }

    private RunUnitSpec reviewUnit(RunCommand.ExecuteRun execution, HarnessReviewInputs inputs) {
        RunCommand.ExecuteReviewRun review = new RunCommand.ExecuteReviewRun(RUN_ID, execution,
                new ReviewRunBinding("TEST-review", ReviewRunBinding.Kind.REVIEW, 7, "a".repeat(40), "TEST-slot", 1), inputs);
        return builder.builtReview(review, new CodexAdapter()).unit();
    }

    private static final HarnessReviewInputs INPUTS = new HarnessReviewInputs(List.of(
            new HarnessReviewInputs.InputFile(HarnessReviewInputs.CONTEXT, "TEST-CONTEXT"),
            new HarnessReviewInputs.InputFile(HarnessReviewInputs.PRIOR_FINDINGS, "TEST-PRIOR")));

    /** Step 6: the command's input files reach the unit, for the runtime to copy into init. */
    @Test
    void aReviewUnitCarriesItsInputs() throws Exception {
        RunUnitSpec unit = reviewUnit(execution(RUN_ID, "TEST-source"), INPUTS);

        assertNotNull(unit.inputs(), "a review unit always carries its inputs");
        assertEquals(Map.of(HarnessReviewInputs.CONTEXT, "TEST-CONTEXT", HarnessReviewInputs.PRIOR_FINDINGS, "TEST-PRIOR"),
                unit.inputs().files());
        assertEquals("/inputs", unit.inputs().path());
    }

    /** No inputs is still an inputs volume, empty: every review unit has the same shape. */
    @Test
    void aReviewWithNoInputsGetsAnEmptyInputsVolume() throws Exception {
        RunUnitSpec unit = reviewUnit();

        assertNotNull(unit.inputs());
        assertEquals(Map.of(), unit.inputs().files());
    }

    @Test
    void aReviewsInitWritesTheInputsAndItsAgentOnlyReadsThem() throws Exception {
        RunUnitSpec unit = reviewUnit(execution(RUN_ID, "TEST-source"), INPUTS);

        assertTrue(unit.init().mounts().contains(Mount.writable("inputs", "/inputs")), unit.init().mounts().toString());
        assertTrue(unit.agent().mounts().contains(Mount.readOnly("inputs", "/inputs")), unit.agent().mounts().toString());
        assertFalse(unit.agent().mounts().contains(Mount.writable("inputs", "/inputs")));
    }

    /** Rebuilding a container to add a mount keeps its entrypoint, as withVariable does. */
    @Test
    void addingTheInputsMountKeepsEachEntrypoint() throws Exception {
        RunUnitSpec plain = reviewUnit();
        RunUnitSpec given = reviewUnit(execution(RUN_ID, "TEST-source"), INPUTS);

        assertEquals(plain.init().entrypoint(), given.init().entrypoint());
        assertEquals(plain.agent().entrypoint(), given.agent().entrypoint());
        assertTrue(given.init().mounts().contains(Mount.writable("inputs", "/inputs")), given.init().mounts().toString());
    }

    @Test
    void theReviewPublisherNeverMountsTheInputs() throws Exception {
        RunUnitSpec unit = reviewUnit(execution(RUN_ID, "TEST-source"), INPUTS);

        assertTrue(unit.publisher().mounts().stream().noneMatch(mount -> mount.volume().equals("inputs")),
                unit.publisher().mounts().toString());
        assertNotNull(unit.inputs(), "guards the guard: the unit does carry inputs");
    }

    /** A draft reads no inputs: the volume is the review's alone. */
    @Test
    void aDraftUnitHasNoInputs() throws Exception {
        assertNull(draftUnit().inputs());
    }

    /** A review's execution as the dispatch sends it: the pull request's target branch as its protected branch. */
    private RunCommand.ExecuteRun targeting(String targetBranch) throws Exception {
        RunCommand.ExecuteRun plain = execution(RUN_ID, "TEST-source");
        return new RunCommand.ExecuteRun(plain.runId(), plain.repo(), plain.remoteUri(), plain.baseBranch(),
                plain.baseCommit(), plain.branch(), plain.prompt(), plain.harness(), plain.model(), plain.agentImage(),
                plain.protectedPaths(), plain.maxWallClockSeconds(), plain.scmCredential(), plain.harnessCredential(),
                false, targetBranch);
    }

    /** Step 5: the agent's own entrypoint is told the review cap, or it cuts a 200 KiB answer at 32 KiB. */
    @Test
    void aReviewRunsAgentIsToldTheReviewCap() throws Exception {
        assertEquals("262144", reviewUnit().agent().environment().get("SPIRE_ARTIFACT_MAX_BYTES"));
    }

    /** A draft's agent keeps the image's own default: the larger cap is the review's alone. */
    @Test
    void aDraftRunsAgentKeepsTheImageDefault() throws Exception {
        assertFalse(draftUnit().agent().environment().containsKey("SPIRE_ARTIFACT_MAX_BYTES"),
                draftUnit().agent().environment().keySet().toString());
    }

    /**
     * Step 5: init keeps the pull request's target branch under refs/spire-base, as a held land fix's init does, so
     * the agent can diff the change against it. The agent itself is never given the variable.
     */
    @Test
    void aReviewRunsInitFetchesTheTargetBranch() throws Exception {
        RunUnitSpec unit = reviewUnit(targeting("TEST-main"));

        assertEquals("TEST-main", unit.init().environment().get("SPIRE_FETCH_BRANCH"));
        assertFalse(unit.agent().environment().containsKey("SPIRE_FETCH_BRANCH"));
    }

    /**
     * The agent works in the pull request's head, so a change could add an AGENTS.override.md that instructs its own
     * reviewer (review of PR #368, security/H-1): a review unit's agent loads no project guidance by itself.
     */
    /** A review's init clones shallow (WorkspaceClone): it is told the depth, and the agent never is. */
    @Test
    void aReviewRunsInitClonesAtTheConfiguredDepth() throws Exception {
        RunUnitSpec unit = reviewUnit(targeting("TEST-main"));

        assertEquals("100", unit.init().environment().get("SPIRE_CLONE_DEPTH"));
        assertFalse(unit.agent().environment().containsKey("SPIRE_CLONE_DEPTH"));
    }

    /** 0 is the operator's way back to the whole history, should a shallow clone ever misread a repository. */
    @Test
    void aDepthOfZeroClonesTheWholeHistory() throws Exception {
        builder.reviewCloneDepth = 0;

        assertFalse(reviewUnit(targeting("TEST-main")).init().environment().containsKey("SPIRE_CLONE_DEPTH"));
    }

    /** A build pushes and a land fix merges from its clone: neither is ever given a depth. */
    @Test
    void aDraftAndABuildCloneTheWholeHistory() throws Exception {
        RunUnitSpec build = builder.builtRun(execution(DRAFT_RUN_ID, "spire/TEST-build"), new CodexAdapter()).unit();

        assertFalse(draftUnit().init().environment().containsKey("SPIRE_CLONE_DEPTH"));
        assertFalse(build.init().environment().containsKey("SPIRE_CLONE_DEPTH"));
    }

    @Test
    void aReviewRunsAgentLoadsNoProjectGuidance() throws Exception {
        String agent = String.join(" ", reviewUnit().agent().argv());

        assertTrue(agent.contains("project_doc_max_bytes=0"), agent);
    }

    /** A draft and a build work in the operator's own repository: their agents keep loading its guidance. */
    @Test
    void aDraftAndABuildStillLoadProjectGuidance() throws Exception {
        String draft = String.join(" ", draftUnit().agent().argv());
        String build = String.join(" ", builder.builtRun(execution(DRAFT_RUN_ID, "spire/TEST-build"), new CodexAdapter()).unit()
                .agent().argv());

        assertFalse(draft.contains("project_doc"), draft);
        assertFalse(build.contains("project_doc"), build);
    }

    private RunUnitSpec draftUnit() throws Exception {
        RunCommand.ExecuteWorkDraftRun draft = new RunCommand.ExecuteWorkDraftRun(DRAFT_RUN_ID,
                execution(DRAFT_RUN_ID, "spire/draft-" + ATTEMPT),
                new WorkDraftBinding("TEST-item", 1, ATTEMPT, WorkDraftBinding.Kind.SPEC, "d".repeat(64)));
        return builder.builtReadOnly(draft, new CodexAdapter()).unit();
    }

    @Test
    void aReviewUnitIsReadOnlyAndCarriesTheReviewCap() throws Exception {
        RunUnitSpec unit = reviewUnit();

        assertEquals(List.of("spire-publish-none"), unit.publisher().argv());
        assertEquals("262144", unit.publisher().environment().get("SPIRE_ARTIFACT_MAX_BYTES"));
        assertFalse(unit.publisher().environment().containsKey("SPIRE_GIT_SECRET"), "a review pushes nothing");
        assertFalse(unit.publisher().environment().containsValue("TEST-reviewer-secret"));
        assertEquals(List.of(Mount.readOnly(RunUnitBuilder.HANDOFF, "/handoff")), unit.publisher().mounts());
        assertEquals("TEST-reviewer-secret", unit.init().environment().get("SPIRE_CLONE_SECRET"),
                "init clones the head with the reviewer's credential; the agent never sees it");
        assertFalse(unit.agent().environment().containsValue("TEST-reviewer-secret"));
    }

    /** A draft keeps its 32 KiB: the larger cap is the review's, never every read-only unit's. */
    @Test
    void aDraftUnitKeepsItsOwnCap() throws Exception {
        String draftCap = draftUnit().publisher().environment().get("SPIRE_ARTIFACT_MAX_BYTES");

        assertNotEquals("262144", draftCap, "32768 or no cap at all, which the publisher reads as 32768");
        assertEquals("262144", reviewUnit().publisher().environment().get("SPIRE_ARTIFACT_MAX_BYTES"));
    }

    /** M5: the forge's host is the one host a cluster unit's fetch proxy lets init reach, kept lower case. */
    @Test
    void aReviewUnitNamesItsForgeHostAsTheFetchHost() throws Exception {
        RunUnitSpec unit = reviewUnit(execution(RUN_ID, "TEST-source", "https://TEST-forge.example/TEST-owner/TEST-repo.git"));

        assertEquals(java.util.Set.of("test-forge.example"), unit.fetchHosts());
    }

    /** A proxying builder, and a review's execution paid with a key, from the model proxy tests' fixture. */
    private final ModelProxyUnitFixture proxied = new ModelProxyUnitFixture() { };

    /** The model call paths Codex's key route names, asked of the adapter the way the builder asks it. */
    private static java.util.Set<String> keyRoutesModelCallPaths(CodexAdapter adapter) {
        dev.codespire.harness.HarnessInvocation keyRun = new dev.codespire.harness.HarnessInvocation("TEST-run",
                "TEST prompt", "/workspace", "TEST-model",
                Map.of(dev.codespire.harness.HarnessInvocation.CREDENTIAL, "TEST-placeholder"),
                java.time.Duration.ofSeconds(60)).proxied();
        java.util.Set<String> named = adapter.credentialRoute(keyRun).orElseThrow().modelCallPaths();
        assertEquals(java.util.Set.of("/v1/responses"), named, "guards the guard: the route names its model call");
        return named;
    }

    /** The launcher counts a refused credential only on these paths, so the builder must hand them over. */
    @Test
    void aProxiedReviewCarriesTheHarnesssModelCallPaths() {
        CodexAdapter adapter = new CodexAdapter();
        RunCommand.ExecuteReviewRun review =
                ModelProxyUnitFixture.review(proxied.reviewExecution(ModelProxyUnitFixture.HARNESS_KEY));

        BuiltUnit built = proxied.proxying(CredentialProxyMode.REVIEWS, dev.codespire.runtime.EgressPolicy.Mode.REPORT)
                .builtReview(review, adapter);

        assertNotNull(built.unit().modelProxy(), "guards the guard: the unit is proxied");
        assertEquals(keyRoutesModelCallPaths(adapter), built.modelCallPaths());
    }

    /** A fork's unit is sealed after it is built; the paths survive the seal. */
    @Test
    void anUntrustedReviewKeepsTheModelCallPathsThroughItsSeal() {
        CodexAdapter adapter = new CodexAdapter();
        RunCommand.ExecuteUntrustedReviewRun fork =
                RunUnitBuilderUntrustedTest.fork(proxied.reviewExecution(ModelProxyUnitFixture.HARNESS_KEY));

        BuiltUnit built = proxied.proxying(CredentialProxyMode.REVIEWS, dev.codespire.runtime.EgressPolicy.Mode.REPORT)
                .builtUntrustedReview(fork, adapter);

        assertEquals(keyRoutesModelCallPaths(adapter), built.modelCallPaths());
    }

    /** With no model proxy the agent holds the credential, and no route of it can be a refused credential. */
    @Test
    void aDirectReviewNamesNoModelCallPath() throws Exception {
        RunCommand.ExecuteReviewRun review = new RunCommand.ExecuteReviewRun(RUN_ID, execution(RUN_ID, "TEST-source"),
                new ReviewRunBinding("TEST-review", ReviewRunBinding.Kind.REVIEW, 7, "a".repeat(40), "TEST-slot", 1),
                HarnessReviewInputs.NONE);

        BuiltUnit built = builder.builtReview(review, new CodexAdapter());

        assertNull(built.unit().modelProxy());
        assertEquals(java.util.Set.of(), built.modelCallPaths());
    }
}
