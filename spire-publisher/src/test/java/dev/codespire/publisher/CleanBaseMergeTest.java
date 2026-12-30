package dev.codespire.publisher;

import dev.codespire.workspace.BaseMerge;
import dev.codespire.workspace.PublishRepo;
import dev.codespire.workspace.WorkspaceClone;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CleanBaseMergeTest {
    private GitFixture git;
    private Path seed;

    @AfterEach
    void release() {
        PublishRepo.releaseAllPackWindows();
    }

    @Test
    void aCleanRepairMergesThePinnedCommitEvenAfterTheBaseAdvances(@TempDir Path dir) throws Exception {
        git = new GitFixture(dir);
        seed = dir.resolve("seed");
        Path workspace = dir.resolve("workspace");
        write("CODE.md", "TEST base side");
        String baseTip = commit("main");
        String cleanBranch = "spire/clean";
        git.run(seed, "git", "checkout", "-q", "-b", cleanBranch, "main~1");
        write("branch.txt", "TEST branch");
        String head = commit(cleanBranch);
        git.run(seed, "git", "checkout", "-q", "main");
        write("later.txt", "TEST after pin");
        commit("main");

        WorkspaceClone.CloneRequest request = new WorkspaceClone.CloneRequest(git.originUri(), head, cleanBranch, workspace, CloneMainTest.CREDENTIAL,
                "TEST-user", "TEST-user@factory.invalid", "main", null);
        CloneMain.populate(request, null, baseTip);

        assertEquals(head + " " + baseTip, git.out(workspace, "git", "log", "-1", "--format=%P"));
        assertTrue(Files.exists(workspace.resolve("branch.txt")));
        assertTrue(Files.readString(workspace.resolve("CODE.md")).contains("TEST base side"));
        assertFalse(Files.exists(workspace.resolve("later.txt")));
        assertEquals("", Files.readString(workspace.resolve(".git").resolve(BaseMerge.CONFLICTS_FILE)));
        assertEquals("", git.out(workspace, "git", "status", "--porcelain"));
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
}
