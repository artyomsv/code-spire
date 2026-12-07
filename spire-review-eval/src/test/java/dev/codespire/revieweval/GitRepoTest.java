package dev.codespire.revieweval;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Every value that reaches git is an object id or a path inside the repository, never an option or a command. */
class GitRepoTest {

    @Test
    void acceptsAnObjectId() {
        String id = "0123456789abcdef0123456789abcdef01234567";

        assertEquals(id, GitRepo.objectId(id));
        assertEquals("abcdef0", GitRepo.objectId("abcdef0"));
    }

    @Test
    void refusesAnObjectIdThatGitCouldReadAsAnOptionOrACommand() {
        assertThrows(IllegalArgumentException.class, () -> GitRepo.objectId("--upload-pack=x"));
        assertThrows(IllegalArgumentException.class, () -> GitRepo.objectId("a;b"));
        assertThrows(IllegalArgumentException.class, () -> GitRepo.objectId("abc"));
        assertThrows(IllegalArgumentException.class, () -> GitRepo.objectId("ABCDEF0"));
        assertThrows(IllegalArgumentException.class, () -> GitRepo.objectId(null));
    }

    @Test
    void acceptsAPathInsideTheRepository(@TempDir Path dir) {
        GitRepo git = new GitRepo(dir);

        assertEquals(".codespire", git.path(".codespire"));
        assertEquals(".codespire.d/", git.path(".codespire.d/"));
        assertEquals(".codespire.d/TEST rules.md", git.path(".codespire.d/TEST rules.md"));
    }

    @Test
    void refusesAPathThatLeavesTheRepositoryOrIsAnOption(@TempDir Path dir) {
        GitRepo git = new GitRepo(dir);

        assertThrows(IllegalArgumentException.class, () -> git.path("--upload-pack=x"));
        assertThrows(IllegalArgumentException.class, () -> git.path("../outside"));
        assertThrows(IllegalArgumentException.class, () -> git.path(".codespire.d/../../outside"));
        assertThrows(IllegalArgumentException.class, () -> git.path(dir.toAbsolutePath().toString()));
        assertThrows(IllegalArgumentException.class, () -> git.path("TEST\nname.md"));
        assertThrows(IllegalArgumentException.class, () -> git.path(""));
    }

    @Test
    void readsTheBlobIdOfAnLsTreeEntry() {
        String id = "0123456789abcdef0123456789abcdef01234567";

        assertEquals(id, GitDiffSource.blobIdOf("100644 blob " + id + "\t.codespire\0"));
        assertNull(GitDiffSource.blobIdOf("040000 tree " + id + "\t.codespire\0"));
        assertNull(GitDiffSource.blobIdOf(""));
    }
}
