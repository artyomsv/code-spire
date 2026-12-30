package dev.codespire.publisher;

import dev.codespire.workspace.BaseMerge;
import dev.codespire.workspace.PublishRepo;
import dev.codespire.workspace.WorkspaceClone;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A pull request that conflicts with its base, from init's merge to the held gate (artyomsv/code-spire#694). A review
 * repair and a land fix take this same path. The base adds, changes and deletes protected files, and both sides change
 * CODE.md, which has two headings underlined with the very line git separates a conflict with: one both sides share, and
 * one of the branch; {@code git} must be on PATH.
 */
class BaseMergeRepairTest {
    private static final String BRANCH = "spire/work-TEST";
    private static final String WORKFLOWS = ".github/workflows/";
    private static final String SHARED = "TEST title\n=======\nTEST text\n";
    private static final String BRANCH_SIDE = SHARED + "TEST branch side\n=======";
    private static final String CHECKPOINT = "\"event\":\"checkpoint\"";

    @TempDir Path dir;
    private final ByteArrayOutputStream output = new ByteArrayOutputStream();
    private GitFixture git;
    private Path seed;
    private Path workspace;
    private String reviewed;
    private String baseTip;

    @BeforeEach
    void conflict() throws Exception {
        git = new GitFixture(dir);
        seed = git.root.resolve("seed");
        workspace = dir.resolve("workspace");
        Files.createDirectories(seed.resolve(WORKFLOWS));
        write("CODE.md", SHARED + "TEST start");
        write("GONE.md", "TEST start");
        write(WORKFLOWS + "changed.yml", "on: TEST-old");
        write(WORKFLOWS + "deleted.yml", "on: TEST-old");
        commit("main");
        git.run(seed, "git", "checkout", "-q", "-b", BRANCH);
        write("CODE.md", BRANCH_SIDE);
        write("GONE.md", "TEST branch side");
        reviewed = commit(BRANCH);
        git.run(seed, "git", "checkout", "-q", "main");
        write("CODE.md", SHARED + "TEST base side");
        Files.delete(seed.resolve("GONE.md"));
        write(WORKFLOWS + "added.yml", "on: TEST-new");
        write(WORKFLOWS + "changed.yml", "on: TEST-new");
        Files.delete(seed.resolve(WORKFLOWS + "deleted.yml"));
        baseTip = commit("main");
    }

    @AfterEach
    void release() {
        PublishRepo.releaseAllPackWindows();
    }

    @Test
    void aCleanRepairMergesThePinnedCommitEvenAfterTheBaseAdvances() throws Exception {
        String cleanBranch = "spire/clean";
        git.run(seed, "git", "checkout", "-q", "-b", cleanBranch, "main~1");
        write("branch.txt", "TEST branch");
        String head = commit(cleanBranch);
        git.run(seed, "git", "checkout", "-q", "main");
        write("later.txt", "TEST after pin");
        commit("main");

        var request = new WorkspaceClone.CloneRequest(git.originUri(), head, cleanBranch, workspace, CloneMainTest.CREDENTIAL,
                "TEST-user", "TEST-user@factory.invalid", "main", null);
        CloneMain.populate(request, null, baseTip);

        assertEquals(head + " " + baseTip, git.out(workspace, "git", "log", "-1", "--format=%P"));
        assertTrue(Files.exists(workspace.resolve("branch.txt")));
        assertTrue(Files.readString(workspace.resolve("CODE.md")).contains("TEST base side"));
        assertFalse(Files.exists(workspace.resolve("later.txt")));
        assertEquals("", Files.readString(workspace.resolve(".git").resolve(BaseMerge.CONFLICTS_FILE)));
        assertEquals("", git.out(workspace, "git", "status", "--porcelain"));
    }

    @Test
    void theAgentFindsTheMergeMadeAndTheConflictsListed() throws Exception {
        init();

        assertEquals(reviewed + " " + baseTip, git.out(workspace, "git", "log", "-1", "--format=%P"));
        assertEquals("", git.out(workspace, "git", "status", "--porcelain"));
        assertEquals("marks: \"CODE.md\"\nno marks: \"GONE.md\"\n",
                Files.readString(workspace.resolve(".git").resolve(BaseMerge.CONFLICTS_FILE)));
        String code = Files.readString(workspace.resolve("CODE.md"));
        assertTrue(code.contains("<<<<<<< HEAD") && code.contains(">>>>>>> spire-base-" + baseTip), code);
        assertEquals("", git.out(workspace, "git", "diff", baseTip, "HEAD", "--", WORKFLOWS), "the base's protected files");
    }

    @Test
    void aResolvedConflictPassesTheGateAndLandingChangesNoProtectedFile() throws Exception {
        init();
        bundle(1);
        resolve();
        bundle(2);

        assertEquals(0, gate(), lines());
        String head = git.out(workspace, "git", "rev-parse", "HEAD");
        assertTrue(lines().contains(CHECKPOINT + ",\"head\":\"" + head + "\""), lines());
        assertEquals(1, lines().split(CHECKPOINT, -1).length - 1, "the save with marks is no checkpoint");
        git.run(workspace, "git", "checkout", "-q", "--detach", baseTip);
        git.run(workspace, "git", "merge", "--no-ff", "--no-edit", head);
        assertEquals("", git.out(workspace, "git", "diff", baseTip, "HEAD", "--", WORKFLOWS));
    }

    @Test
    void marksThatAreLeftAreNeverPublished() throws Exception {
        init();
        bundle(1);

        unresolved();
        assertTrue(lines().contains("CODE.md"), lines());
        assertFalse(lines().contains(CHECKPOINT), lines());
    }

    /** Half a resolution: the end mark is gone, and one more opening or separator line than the file has by itself is left. */
    @ParameterizedTest
    @ValueSource(strings = {"<<<<<<< HEAD\n", "=======\n", "=======\r\n"})
    void oneMarkThatIsLeftIsEnough(String mark) throws Exception {
        init();
        resolve();
        Files.writeString(workspace.resolve("CODE.md"), BRANCH_SIDE + "\n" + mark + "TEST base side\n");
        git.run(workspace, "git", "commit", "-am", "TEST half resolved");
        bundle(1);

        unresolved();
        assertFalse(lines().contains(CHECKPOINT), lines());
    }

    /** Nothing conflicted there, so the line can only be a heading the agent wrote. */
    @Test
    void aNewUnderlineInAFileThatMergedCleanlyIsNoMark() throws Exception {
        init();
        resolve();
        Files.writeString(workspace.resolve("README.md"), "TEST Release\n=======\n<<<<<<< HEAD\n");
        git.run(workspace, "git", "commit", "-am", "TEST release notes");
        bundle(1);

        assertEquals(0, gate(), lines());
        assertTrue(lines().contains(CHECKPOINT), lines());
    }

    @Test
    void aMarkInAConflictedFileThatWasRenamedIsStillFound() throws Exception {
        init();
        resolve();
        git.run(workspace, "git", "mv", "CODE.md", "MOVED.md");
        Files.writeString(workspace.resolve("MOVED.md"), BRANCH_SIDE + "\n=======\nTEST base side\n");
        git.run(workspace, "git", "commit", "-am", "TEST half resolved and moved");
        bundle(1);

        unresolved();
        assertTrue(lines().contains("MOVED.md"), lines());
    }

    /** The agent can rewrite init's merge commit, so that commit is no proof of what conflicted. */
    @Test
    void aHalfResolutionAmendedIntoTheMergeIsStillFound() throws Exception {
        init();
        Files.writeString(workspace.resolve("CODE.md"), BRANCH_SIDE + "\n=======\nTEST base side\n");
        Files.delete(workspace.resolve("GONE.md"));
        git.run(workspace, "git", "commit", "-a", "--amend", "--no-edit");
        bundle(1);

        unresolved();
    }

    /** The conflict has no marks and the agent may not touch the file, so the branch's side would undo the base's deletion. */
    @Test
    void aProtectedFileTheBaseDeletedAndTheBranchChangedNeedsAPerson() throws Exception {
        git.run(seed, "git", "checkout", "-q", BRANCH);
        write(WORKFLOWS + "deleted.yml", "on: TEST-branch");
        reviewed = commit(BRANCH);
        init();
        resolve();
        bundle(1);

        assertEquals(1, gate(), lines());

        assertTrue(lines().contains("gate_refused"), lines());
        assertTrue(lines().contains(WORKFLOWS + "deleted.yml"), lines());
        assertFalse(lines().contains(CHECKPOINT), lines());
    }

    /** The publisher beside a live agent: the refusal ends it before DONE, and the summary is on the handoff by then. */
    @Test
    @Timeout(60)
    void aRefusalBesideALiveAgentStillReportsTheSummary() throws Exception {
        init();
        Files.writeString(workspace.resolve(WORKFLOWS + "added.yml"), "on: TEST-agent\n");
        resolve();
        Files.writeString(git.handoff.resolve(HandoffFiles.STEP_SUMMARY), "{\"deviations\":[\"LEFT T1: TEST reason\"]}");
        bundle(1);

        assertEquals(1, PublisherMain.publish(config(), held(), outcome()), lines());

        assertTrue(lines().contains("gate_refused"), lines());
        assertTrue(lines().contains("LEFT T1: TEST reason"), lines());
    }

    @Test
    void anAgentThatPutsTheOldProtectedFilesBackIsRefusedAndItsSummaryIsKept() throws Exception {
        init();
        git.run(workspace, "git", "checkout", reviewed, "--", WORKFLOWS);
        resolve();
        bundle(1);
        Files.writeString(git.handoff.resolve(HandoffFiles.STEP_SUMMARY), "{\"deviations\":[\"LEFT T1: TEST reason\"]}");

        assertEquals(1, gate(), lines());

        assertTrue(lines().contains("gate_refused"), lines());
        assertTrue(lines().contains(WORKFLOWS + "changed.yml"), lines());
        assertTrue(lines().contains("LEFT T1: TEST reason"), lines());
    }

    @Test
    void aProtectedFileTheAgentChangedIsRefused() throws Exception {
        init();
        Files.writeString(workspace.resolve(WORKFLOWS + "added.yml"), "on: TEST-agent\n");
        resolve();
        bundle(1);

        assertEquals(1, gate(), lines());

        assertTrue(lines().contains("gate_refused"), lines());
        assertTrue(lines().contains(WORKFLOWS + "added.yml"), lines());
        assertFalse(lines().contains(CHECKPOINT), lines());
    }

    /** The branch already holds the base: nothing to merge, and the agent reads an empty list. */
    @Test
    void aBaseThatIsMergedAlreadyIsLeftAlone() throws Exception {
        CloneMain.populate(request(), null, git.base);

        assertEquals(reviewed, git.out(workspace, "git", "rev-parse", "HEAD"));
        assertEquals("", Files.readString(workspace.resolve(".git").resolve(BaseMerge.CONFLICTS_FILE)));
    }

    @Test
    void aBaseCommitTheCloneDoesNotHoldStopsTheRunBeforeTheAgent() {
        assertThrows(IllegalArgumentException.class, () -> CloneMain.populate(request(), null, "f".repeat(40)));
    }

    private void init() throws Exception {
        CloneMain.populate(request(), null, baseTip);
    }

    private WorkspaceClone.CloneRequest request() {
        return new WorkspaceClone.CloneRequest(git.originUri(), reviewed, BRANCH, workspace, CloneMainTest.CREDENTIAL,
                "TEST-user", "TEST-user@factory.invalid", "main", null);
    }

    private void resolve() throws Exception {
        Files.writeString(workspace.resolve("CODE.md"), BRANCH_SIDE + "\nTEST base side\n");
        Files.delete(workspace.resolve("GONE.md"));
        git.run(workspace, "git", "add", "-A");
        git.run(workspace, "git", "commit", "-m", "TEST resolved");
    }

    /** As the agent image saves its work. */
    private void bundle(int number) throws Exception {
        git.run(workspace, "git", "bundle", "create", git.handoff.resolve(number + ".bundle").toString(), reviewed + "..HEAD");
    }

    private void unresolved() {
        assertEquals(1, gate(), lines());
        assertTrue(lines().contains("\"cause\":\"MERGE_UNRESOLVED\""), lines());
    }

    private int gate() {
        return PublisherMain.gateEnded(new PublisherMain.Gated(config(), held(), GateUpload.startedNow(Map.of())), outcome());
    }

    private PublisherConfig config() {
        return new PublisherConfig(git.originUri(), BRANCH, reviewed, BRANCH, List.of(), 10_000_000L, null, git.handoff, "main");
    }

    private PublicationPolicy held() {
        return PublicationPolicy.fromEnv(PublicationPolicy.Mode.HELD, Map.of("SPIRE_MERGED_BASE_TIP", baseTip));
    }

    private OutcomeWriter outcome() {
        return new OutcomeWriter(new PrintStream(output, true, StandardCharsets.UTF_8));
    }

    private void write(String file, String content) throws Exception {
        Files.writeString(seed.resolve(file), content + "\n");
    }

    private String commit(String branch) throws Exception {
        git.run(seed, "git", "add", "-A");
        git.run(seed, "git", "commit", "-m", "TEST " + branch);
        git.run(seed, "git", "push", "origin", branch);
        return git.out(seed, "git", "rev-parse", "HEAD");
    }

    private String lines() {
        return output.toString(StandardCharsets.UTF_8);
    }
}
