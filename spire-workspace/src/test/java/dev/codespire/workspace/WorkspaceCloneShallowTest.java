package dev.codespire.workspace;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.CommitBuilder;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectInserter;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.RefUpdate;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.TreeFormatter;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.revwalk.filter.RevFilter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A review run's clone (a {@link WorkspaceClone.CloneRequest#shallowDepth() depth}): the pull request's head and target
 * branch only, deepened until the merge base the agent's {@code git merge-base} finds is the one a full clone gives.
 */
class WorkspaceCloneShallowTest {

    private static final GitCredential CREDENTIAL = new GitCredential("spire-bot", "TEST-secret");

    @TempDir
    Path tmp;

    private Repository origin;

    private String originUri;

    private int clock;

    /** JGit's pack windows outlive Git.close(); on Windows that blocks @TempDir's cleanup. */
    @AfterEach
    void releasePackWindows() {
        if (origin != null) origin.close();
        PublishRepo.releaseAllPackWindows();
    }

    @BeforeEach
    void bareOrigin() throws Exception {
        Path bare = tmp.resolve("origin.git");
        Git.init().setBare(true).setDirectory(bare.toFile()).setInitialBranch("main").call().close();
        origin = Git.open(bare.toFile()).getRepository();
        originUri = bare.toUri().toString();
    }

    /** One commit whose tree holds one file named after it, so every commit is distinct. */
    private ObjectId commit(String name, ObjectId... parents) throws IOException {
        try (ObjectInserter inserter = origin.newObjectInserter()) {
            ObjectId blob = inserter.insert(Constants.OBJ_BLOB, name.getBytes(StandardCharsets.UTF_8));
            TreeFormatter tree = new TreeFormatter();
            tree.append(name + ".md", FileMode.REGULAR_FILE, blob);
            CommitBuilder commit = new CommitBuilder();
            commit.setTreeId(inserter.insert(tree));
            commit.setParentIds(parents);
            PersonIdent seed = new PersonIdent("seed", "seed@factory.invalid",
                    Instant.ofEpochSecond(1_000_000L + clock++), ZoneOffset.UTC);
            commit.setAuthor(seed);
            commit.setCommitter(seed);
            commit.setMessage(name);
            ObjectId id = inserter.insert(commit);
            inserter.flush();
            return id;
        }
    }

    /** A chain of commits named prefix1..prefixN on top of parent (none for a root); element i is prefix(i+1). */
    private List<ObjectId> chain(String prefix, int length, ObjectId parent) throws IOException {
        List<ObjectId> commits = new ArrayList<>();
        ObjectId previous = parent;
        for (int i = 1; i <= length; i++) {
            previous = previous == null ? commit(prefix + i) : commit(prefix + i, previous);
            commits.add(previous);
        }
        return commits;
    }

    private void ref(String name, ObjectId id) throws IOException {
        RefUpdate update = origin.updateRef(name);
        update.setNewObjectId(id);
        update.setForceUpdate(true);
        RefUpdate.Result result = update.update();
        assertTrue(result == RefUpdate.Result.NEW || result == RefUpdate.Result.FORCED, result.name());
    }

    private WorkspaceClone.CloneRequest request(ObjectId base, String branch, Path ws, int depth) {
        return new WorkspaceClone.CloneRequest(originUri, base.name(), branch, ws, CREDENTIAL, "spire-bot",
                "spire-bot@factory.invalid", "main", null).withShallowDepth(depth);
    }

    /** What the agent's {@code git merge-base refs/spire-base/main HEAD} reads in the workspace. */
    private static ObjectId mergeBaseIn(Path ws) throws Exception {
        try (Git git = Git.open(ws.toFile()); RevWalk walk = new RevWalk(git.getRepository())) {
            Repository repository = git.getRepository();
            walk.setRevFilter(RevFilter.MERGE_BASE);
            walk.markStart(walk.parseCommit(repository.resolve(Constants.HEAD)));
            walk.markStart(walk.parseCommit(repository.resolve(WorkspaceClone.BASE_REF_PREFIX + "main")));
            RevCommit mergeBase = walk.next();
            return mergeBase == null ? null : mergeBase.getId();
        }
    }

    private static boolean holds(Path ws, ObjectId commit) throws Exception {
        try (Git git = Git.open(ws.toFile())) {
            return git.getRepository().getObjectDatabase().has(commit);
        }
    }

    @Test
    void aReviewClonesTheHeadAndTargetShallowWithTheTrueMergeBase() throws Exception {
        List<ObjectId> main = chain("X", 30, null);
        List<ObjectId> feature = chain("F", 2, main.get(27));
        ref("refs/heads/main", main.get(29));
        ref("refs/heads/feature", feature.get(1));
        ref("refs/heads/unrelated", commit("U1"));
        Path ws = tmp.resolve("ws");

        WorkspaceClone.populate(request(feature.get(1), "feature", ws, 5));

        assertEquals(main.get(27), mergeBaseIn(ws), "the commit the feature branched from");
        assertTrue(Files.exists(ws.resolve("F2.md")), "the head is checked out");
        try (Git git = Git.open(ws.toFile())) {
            Repository repository = git.getRepository();
            assertEquals(feature.get(1), repository.resolve(Constants.HEAD));
            assertEquals(main.get(29), repository.resolve(WorkspaceClone.BASE_REF_PREFIX + "main"));
            assertFalse(repository.getObjectDatabase().getShallowCommits().isEmpty(), "the history is cut");
            assertTrue(git.remoteList().call().isEmpty(), "the remote is removed after the fetch");
        }
        assertFalse(holds(ws, main.get(0)), "the root is below the depth");
        assertFalse(holds(ws, origin.resolve("refs/heads/unrelated")), "another branch is not fetched");
    }

    @Test
    void aMergeBaseBelowTheFirstDepthIsReachedByDeepening() throws Exception {
        List<ObjectId> main = chain("X", 40, null);
        List<ObjectId> feature = chain("F", 9, main.get(29));
        ref("refs/heads/main", main.get(39));
        ref("refs/heads/feature", feature.get(8));
        Path ws = tmp.resolve("ws");

        WorkspaceClone.populate(request(feature.get(8), "feature", ws, 3));

        assertEquals(main.get(29), mergeBaseIn(ws));
        assertFalse(holds(ws, main.get(0)), "deepened to 12, not the whole history");
    }

    /**
     * The feature branched from X5, ran 20 commits, then merged X1 back in. At depth 12 the feature's own chain is cut
     * before X5, while X1 is one step from its head: a walk on that clone reads X1 as the merge base, which is wrong.
     * The cut commit above X1 makes init deepen until X5 is the merge base again.
     */
    @Test
    void aCutAboveACommonAncestorThatIsNotTheMergeBaseDeepensUntilTheTrueOne() throws Exception {
        List<ObjectId> main = chain("X", 10, null);
        List<ObjectId> feature = chain("P", 20, main.get(4));
        ObjectId head = commit("H", feature.get(19), main.get(0));
        ref("refs/heads/main", main.get(9));
        ref("refs/heads/feature", head);
        Path ws = tmp.resolve("ws");

        WorkspaceClone.populate(request(head, "feature", ws, 3));

        assertEquals(main.get(4), mergeBaseIn(ws), "X5, not X1");
    }

    /**
     * A merge base more than {@value ShallowReviewClone#MAX_SHALLOW_DEPTH} commits below the target: past the cap
     * the shallow clone is made whole, so the history is complete and the merge base is the true one.
     */
    @Test
    void pastTheCapTheShallowCloneIsMadeWhole() throws Exception {
        List<ObjectId> main = chain("X", ShallowReviewClone.MAX_SHALLOW_DEPTH + 100, null);
        List<ObjectId> feature = chain("F", 2, main.get(0));
        ref("refs/heads/main", main.get(main.size() - 1));
        ref("refs/heads/feature", feature.get(1));
        Path ws = tmp.resolve("ws");

        WorkspaceClone.populate(request(feature.get(1), "feature", ws, 100));

        assertEquals(main.get(0), mergeBaseIn(ws));
        assertTrue(holds(ws, main.get(0)));
        try (Git git = Git.open(ws.toFile())) {
            assertTrue(git.getRepository().getObjectDatabase().getShallowCommits().isEmpty(), "nothing is cut");
        }
    }

    @Test
    void aNegativeDepthIsRefused() {
        WorkspaceClone.CloneRequest request = new WorkspaceClone.CloneRequest(originUri, "a".repeat(40), "feature",
                tmp.resolve("ws"), CREDENTIAL, "spire-bot", "spire-bot@factory.invalid", "main", null);

        assertTrue(assertThrows(IllegalArgumentException.class, () -> request.withShallowDepth(-1)).getMessage()
                .contains("negative"));
    }

    @Test
    void aHeadBranchTheForgeNoLongerHasFallsBackToEveryBranch() throws Exception {
        List<ObjectId> main = chain("X", 6, null);
        ref("refs/heads/main", main.get(5));
        Path ws = tmp.resolve("ws");

        // A reply after the pull request merged and its branch was deleted: the reviewed commit is on main now.
        WorkspaceClone.populate(request(main.get(4), "deleted-branch", ws, 2));

        try (Git git = Git.open(ws.toFile())) {
            assertEquals(main.get(4), git.getRepository().resolve(Constants.HEAD), "the run starts, it is not refused");
        }
    }

    /**
     * A fork keeps the whole clone: its pull ref is fetched with JGit object checking, which also requires a complete
     * history, and a shallow fetch fails it ("peer did not supply a complete object graph").
     */
    @Test
    void aForkClonesTheWholeHistoryWithItsObjectCheck() throws Exception {
        List<ObjectId> main = chain("X", 20, null);
        ObjectId fork = commit("FORK", main.get(17));
        ref("refs/heads/main", main.get(19));
        ref("refs/pull/7/head", fork);
        Path ws = tmp.resolve("ws");

        WorkspaceClone.populate(new WorkspaceClone.CloneRequest(originUri, fork.name(), "spire/review-7", ws,
                CREDENTIAL, "spire-bot", "spire-bot@factory.invalid", "main", "refs/pull/7/head")
                .withShallowDepth(4));

        assertEquals(main.get(17), mergeBaseIn(ws));
        assertTrue(Files.exists(ws.resolve("FORK.md")));
        assertTrue(holds(ws, main.get(0)), "the whole history");
    }

    @Test
    void aRequestThatKeepsNoBaseBranchClonesEverything() throws Exception {
        List<ObjectId> main = chain("X", 8, null);
        ref("refs/heads/main", main.get(7));
        Path ws = tmp.resolve("ws");

        WorkspaceClone.populate(new WorkspaceClone.CloneRequest(originUri, main.get(7).name(), "work", ws,
                CREDENTIAL, "spire-bot", "spire-bot@factory.invalid", null, null).withShallowDepth(2));

        assertTrue(holds(ws, main.get(0)), "no merge base to make whole, so the whole history");
    }
}
