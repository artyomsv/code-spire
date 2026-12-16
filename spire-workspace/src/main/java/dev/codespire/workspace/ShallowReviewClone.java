package dev.codespire.workspace;

import org.eclipse.jgit.api.FetchCommand;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.api.errors.TransportException;
import org.eclipse.jgit.errors.MissingObjectException;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.revwalk.filter.RevFilter;
import org.eclipse.jgit.transport.RefSpec;
import org.eclipse.jgit.transport.TagOpt;
import org.eclipse.jgit.transport.URIish;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;
import org.eclipse.jgit.util.FileUtils;

import java.io.IOException;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * A review run's clone ({@link WorkspaceClone.CloneRequest#shallow()}): only the pull request's head and its target
 * branch, {@link WorkspaceClone.CloneRequest#shallowDepth() that many} commits deep, deeper until {@link #whole}
 * holds, so the agent's {@code git merge-base} and {@code git diff} read what a full clone would give them. Past
 * {@value #MAX_SHALLOW_DEPTH} it fetches every branch whole. A full clone of a large repository took 56 to 59 s of a
 * 75 s run start (homelab, 2026-12-15).
 */
final class ShallowReviewClone {

    /** Each deeper try multiplies the depth by this. */
    static final int DEEPEN_FACTOR = 4;

    /** The deepest shallow fetch; past it, the whole history of every branch. 100, 400, 1600, then everything. */
    static final int MAX_SHALLOW_DEPTH = 1600;

    static final String REMOTE = "origin";

    private ShallowReviewClone() {
    }

    /**
     * The head and target branch at the request's depth, then 4 times deeper until {@link #whole} holds, and past
     * {@value #MAX_SHALLOW_DEPTH} every branch whole; then the same checkout as a full clone. A head branch the forge
     * no longer has (a reply after the branch was deleted) refuses the fetch; then every branch is fetched whole, as a
     * full clone would have, and the base commit may still be on the target.
     *
     * <p>Each try starts from an empty repository. JGit's deepening fetch into a shallow clone that holds many commits
     * fails ("Expected ACK/NAK, got: unshallow", JGit 7.8.1, CI 2026-12-15), so a deeper try fetches anew.
     */
    static void populate(WorkspaceClone.CloneRequest request) throws GitAPIException, IOException {
        int depth = request.shallowDepth();
        Try outcome = attempt(request, depth);
        while (outcome == Try.TOO_SHALLOW && depth < MAX_SHALLOW_DEPTH) {
            depth = Math.min(depth * DEEPEN_FACTOR, MAX_SHALLOW_DEPTH);
            outcome = attempt(request, depth);
        }
        if (outcome == Try.CLONED) return;
        try (Git git = empty(request)) {
            RefSpec every = new RefSpec("+" + Constants.R_HEADS + "*:" + Constants.R_REMOTES + REMOTE + "/*");
            fetchOf(git, request, List.of(every)).call();
            WorkspaceClone.checkoutAndConfigure(git, request);
        }
    }

    private enum Try { CLONED, TOO_SHALLOW, REFUSED }

    /** One shallow fetch into an empty repository; checked out when it is {@link #whole}. */
    private static Try attempt(WorkspaceClone.CloneRequest request, int depth) throws GitAPIException, IOException {
        try (Git git = empty(request)) {
            try {
                fetchOf(git, request, branches(request)).setDepth(depth).call();
            } catch (TransportException refused) {
                return Try.REFUSED;
            }
            if (!whole(git.getRepository(), request)) return Try.TOO_SHALLOW;
            WorkspaceClone.checkoutAndConfigure(git, request);
            return Try.CLONED;
        }
    }

    /** A new repository in the workspace, with the remote; an earlier try's repository is deleted first. */
    private static Git empty(WorkspaceClone.CloneRequest request) throws GitAPIException, IOException {
        FileUtils.delete(request.workspace().resolve(Constants.DOT_GIT).toFile(),
                FileUtils.RECURSIVE | FileUtils.SKIP_MISSING);
        Git git = Git.init().setDirectory(request.workspace().toFile()).call();
        try {
            git.remoteAdd().setName(REMOTE).setUri(new URIish(request.remoteUri())).call();
            return git;
        } catch (URISyntaxException bad) {
            git.close();
            throw new IllegalArgumentException("the remote URI does not parse: " + bad.getMessage(), bad);
        }
    }

    /** The target branch, and the head's branch unless it is the target itself. */
    private static List<RefSpec> branches(WorkspaceClone.CloneRequest request) {
        List<RefSpec> specs = new ArrayList<>();
        specs.add(branchSpec(request.baseBranch()));
        if (!request.branch().equals(request.baseBranch())) specs.add(branchSpec(request.branch()));
        return specs;
    }

    private static RefSpec branchSpec(String branch) {
        return new RefSpec("+" + Constants.R_HEADS + branch + ":" + Constants.R_REMOTES + REMOTE + "/" + branch);
    }

    private static FetchCommand fetchOf(Git git, WorkspaceClone.CloneRequest request, List<RefSpec> specs) {
        GitCredential credential = request.credential();
        return git.fetch().setRemote(REMOTE).setRefSpecs(specs).setTagOpt(TagOpt.NO_TAGS)
                .setTimeout(WorkspaceClone.FETCH_TIMEOUT_SECONDS)
                .setCredentialsProvider(new UsernamePasswordCredentialsProvider(
                        credential.username(), credential.secret()));
    }

    /**
     * Whether the agent's diffs read what a full clone would give: the base commit is here, the target branch has a
     * merge base with it, and no commit above that merge base, on either side, lost its parents to the depth. A cut
     * commit there could hide the true merge base and make a wrong one look right, so any cut one means deeper.
     */
    static boolean whole(Repository repository, WorkspaceClone.CloneRequest request) throws IOException {
        ObjectId base = repository.resolve(request.baseCommit());
        Ref target = repository.exactRef(Constants.R_REMOTES + REMOTE + "/" + request.baseBranch());
        if (base == null || target == null || !repository.getObjectDatabase().has(base)) return false;
        try {
            ObjectId mergeBase = mergeBaseOf(repository, base, target.getObjectId());
            return mergeBase != null && !cutAbove(repository, base, target.getObjectId(), mergeBase);
        } catch (MissingObjectException beyondTheDepth) {
            return false;
        }
    }

    /** What {@code git merge-base} reads; null when the two histories do not meet in this clone. */
    private static ObjectId mergeBaseOf(Repository repository, ObjectId head, ObjectId target) throws IOException {
        try (RevWalk walk = new RevWalk(repository)) {
            walk.setRevFilter(RevFilter.MERGE_BASE);
            walk.markStart(walk.parseCommit(head));
            walk.markStart(walk.parseCommit(target));
            RevCommit mergeBase = walk.next();
            return mergeBase == null ? null : mergeBase.getId();
        }
    }

    /**
     * Whether a commit above the merge base, on either side, is cut. {@code next()} and not a for loop: the iterator
     * wraps a missing object in an unchecked exception that {@link #whole} would not catch.
     */
    private static boolean cutAbove(Repository repository, ObjectId head, ObjectId target, ObjectId mergeBase)
            throws IOException {
        Set<ObjectId> cut = repository.getObjectDatabase().getShallowCommits();
        try (RevWalk walk = new RevWalk(repository)) {
            walk.markStart(walk.parseCommit(head));
            walk.markStart(walk.parseCommit(target));
            walk.markUninteresting(walk.parseCommit(mergeBase));
            RevCommit above = walk.next();
            while (above != null && !cut.contains(above)) above = walk.next();
            return above != null;
        }
    }
}
