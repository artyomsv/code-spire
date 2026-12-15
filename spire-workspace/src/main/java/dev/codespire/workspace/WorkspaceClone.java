package dev.codespire.workspace;

import org.eclipse.jgit.api.FetchCommand;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.ResetCommand;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.api.errors.TransportException;
import org.eclipse.jgit.errors.MissingObjectException;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.RefUpdate;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.StoredConfig;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.revwalk.filter.RevFilter;
import org.eclipse.jgit.transport.RefSpec;
import org.eclipse.jgit.transport.TagOpt;
import org.eclipse.jgit.transport.URIish;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongConsumer;
import java.util.regex.Pattern;

/**
 * Populates the agent's workspace: a working tree at an explicit base commit on a fresh branch
 * (RUN-TOPOLOGY §4). Runs in the init container, which holds the READ credential only.
 *
 * <p>Three things it does on purpose, beyond the clone:
 * <ul>
 *   <li><b>The branch starts at the base commit, not at the remote's head.</b> The command names a
 *       commit so the run is reproducible and the publisher's diff has a fixed floor; a head that
 *       moved between dispatch and clone would silently change both.</li>
 *   <li><b>The commit identity is written into the repository's own config</b>, so every commit the
 *       agent makes — and every autosave — is authored by the machine account without the image
 *       or the harness having to know its name.</li>
 *   <li><b>The remote is removed.</b> The agent holds no credential and could not push anyway; but a
 *       remote that is present invites a harness to try, and its failure output would carry the
 *       URL. Nothing the agent needs points at the forge.</li>
 * </ul>
 *
 * <p>A review run names a {@link CloneRequest#shallowDepth() depth}: it fetches only the pull request's head and its
 * target branch, that many commits deep, and deepens until the merge base of the two and every commit above it on
 * either side are whole, so the agent's {@code git merge-base} and {@code git diff} read what a full clone would give
 * them. Past {@value #MAX_SHALLOW_DEPTH} it fetches the whole history of every branch. A build names no depth: it
 * pushes, and a land fix merges, from a clone that must hold the history. A fork clones whole ({@link
 * CloneRequest#shallow()}).
 */
public final class WorkspaceClone {

    /** Where a kept base branch lives once the remote is gone; outside {@code refs/remotes} on purpose. */
    public static final String BASE_REF_PREFIX = "refs/spire-base/";

    /**
     * The only ref init fetches besides the clone: a pull request's own head on GitHub or GitLab. Kept equal to
     * {@code PullRefs.PATTERN} in spire-contract (this module does not depend on it; a run-worker test asserts the
     * two strings are equal) and matched against the WHOLE string.
     */
    public static final String FETCH_REF_PATTERN = "refs/(pull|merge-requests)/[1-9][0-9]{0,17}/head";

    /** Where a fetched pull head is kept locally. */
    static final String PULL_HEAD_REF = "refs/spire-head/pull";

    private static final Pattern FETCH_REF = Pattern.compile(FETCH_REF_PATTERN);

    private static final int FETCH_ATTEMPTS = 3;

    private static final long FETCH_RETRY_MILLIS = 2000;

    /**
     * The pull ref fetch's transport timeout, in seconds. JGit's default is none, so a forge that accepts the connection
     * and then stalls would hold the init container until the run's own deadline; with this the attempt fails, and the
     * retry loop above gets its turn.
     */
    private static final int FETCH_TIMEOUT_SECONDS = 120;

    /** Each deepening multiplies the depth by this. */
    static final int DEEPEN_FACTOR = 4;

    /** The deepest shallow fetch; past it, the whole history of every branch. 100, 400, 1600, then everything. */
    static final int MAX_SHALLOW_DEPTH = 1600;

    private static final String REMOTE = "origin";

    private WorkspaceClone() {
    }

    private static void sleepMillis(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting to refetch the pull ref", interrupted);
        }
    }

    /**
     * Everything one clone needs, so an entry point takes one value instead of nine arguments.
     *
     * @param baseCommit a commit id (full or abbreviated) reachable from some branch of the remote, or from
     *                   {@code fetchRef}
     * @param baseBranch the remote's branch to keep as {@value #BASE_REF_PREFIX}{@code <baseBranch>} (M4 slice 7a: a
     *                   land fix merges its pull request's base); null keeps nothing
     * @param fetchRef   a pull request's own head, fetched first for a fork whose head is on no branch; null fetches
     *                   nothing, anything but a pull request head ref is refused before any network call
     */
    public record CloneRequest(String remoteUri, String baseCommit, String branch, Path workspace,
                               GitCredential credential, String authorName, String authorEmail,
                               String baseBranch, String fetchRef, int shallowDepth) {

        /**
         * @param shallowDepth how many commits deep the first fetch reaches (a review run); 0 clones the whole history
         *                     of every branch, and so does a request that keeps no base branch, having no merge base
         *                     to make whole, or that fetches a fork's pull ref ({@link #shallow()})
         */
        public CloneRequest {
            if (shallowDepth < 0) throw new IllegalArgumentException("shallowDepth is negative: " + shallowDepth);
        }

        /** The whole history: every request before the shallow review clone. */
        public CloneRequest(String remoteUri, String baseCommit, String branch, Path workspace,
                            GitCredential credential, String authorName, String authorEmail,
                            String baseBranch, String fetchRef) {
            this(remoteUri, baseCommit, branch, workspace, credential, authorName, authorEmail, baseBranch, fetchRef,
                    0);
        }

        /** The same request at another depth; every component is named once, here. */
        public CloneRequest withShallowDepth(int depth) {
            return new CloneRequest(remoteUri, baseCommit, branch, workspace, credential, authorName, authorEmail,
                    baseBranch, fetchRef, depth);
        }

        /**
         * A fork's head comes from its pull ref, fetched with JGit's object check, and that check also walks the
         * history for completeness, which a shallow fetch cannot give ("peer did not supply a complete object graph").
         * The check guards a stranger's objects, so a fork keeps the whole clone and the check.
         */
        boolean shallow() {
            return shallowDepth > 0 && baseBranch != null && fetchRef == null;
        }
    }

    /**
     * A fork's head is on no branch of the base repository, so it is read from the pull request's own ref. The forge
     * may lag behind the webhook, so a head that is not there yet is refetched, 2 s apart, up to 3 tries in all.
     */
    private static void fetchPullRef(Git git, CloneRequest request, LongConsumer sleeper)
            throws GitAPIException, IOException {
        GitCredential credential = request.credential();
        String lastError = null;
        for (int attempt = 1; attempt <= FETCH_ATTEMPTS; attempt++) {
            try {
                git.fetch().setRemote("origin")
                        .setRefSpecs(new RefSpec("+" + request.fetchRef() + ":" + PULL_HEAD_REF))
                        .setCheckFetchedObjects(true)
                        .setTimeout(FETCH_TIMEOUT_SECONDS)
                        .setCredentialsProvider(new UsernamePasswordCredentialsProvider(
                                credential.username(), credential.secret()))
                        .call();
                lastError = null;
                ObjectId resolved = git.getRepository().resolve(request.baseCommit());
                if (resolved != null && git.getRepository().getObjectDatabase().has(resolved)) return;
            } catch (TransportException transport) {
                // A ref the forge has not created yet makes JGit throw ("Remote does not have <ref> available for
                // fetch"), which cannot be told from an unreachable host or a refused credential by type, so any
                // transport error uses an attempt; the last message is kept for the final failure.
                lastError = transport.getMessage();
            }
            if (attempt < FETCH_ATTEMPTS) sleeper.accept(FETCH_RETRY_MILLIS);
        }
        throw new IllegalArgumentException("base commit " + request.baseCommit() + " is not on " + request.fetchRef()
                + " after " + FETCH_ATTEMPTS + " fetches; the forge does not hold the pull request head"
                + (lastError == null ? "" : " (last error: " + lastError + ")"));
    }

    private static void keepBase(Repository repository, String baseBranch) throws IOException {
        Ref tracked = repository.exactRef(Constants.R_REMOTES + "origin/" + baseBranch);
        if (tracked == null || tracked.getObjectId() == null) {
            throw new IllegalArgumentException("the remote has no branch " + baseBranch + " to merge from");
        }
        RefUpdate update = repository.updateRef(BASE_REF_PREFIX + baseBranch);
        update.setNewObjectId(tracked.getObjectId());
        RefUpdate.Result result = update.update();
        if (result != RefUpdate.Result.NEW && result != RefUpdate.Result.FORCED) {
            throw new IOException("could not keep the base branch " + baseBranch + ": " + result);
        }
    }

    /**
     * @param baseCommit a commit id (full or abbreviated) reachable from some branch of the remote
     * @throws IllegalArgumentException when the remote holds no such commit — the run cannot start
     *                                  from a floor the forge does not have
     */
    public static void populate(String remoteUri, String baseCommit, String branch, Path workspace,
                                GitCredential credential, String authorName, String authorEmail)
            throws GitAPIException, IOException {
        populate(remoteUri, baseCommit, branch, workspace, credential, authorName, authorEmail, null);
    }

    /**
     * The same, keeping the remote's {@code baseBranch} as {@value #BASE_REF_PREFIX}{@code <baseBranch>} (M4 slice
     * 7a). A land fix merges its pull request's base, and removing {@code origin} deletes every
     * {@code refs/remotes/origin/*} ref, so the base is copied out of that namespace first. Null keeps nothing.
     */
    public static void populate(String remoteUri, String baseCommit, String branch, Path workspace,
                                GitCredential credential, String authorName, String authorEmail, String baseBranch)
            throws GitAPIException, IOException {
        populate(new CloneRequest(remoteUri, baseCommit, branch, workspace, credential, authorName, authorEmail,
                baseBranch, null));
    }

    /** The same from one request: the clone, an optional pull ref fetch, the base branch kept. */
    public static void populate(CloneRequest request) throws GitAPIException, IOException {
        populate(request, WorkspaceClone::sleepMillis);
    }

    /** The same with an injectable retry sleep, so a test does not wait. */
    static void populate(CloneRequest request, LongConsumer sleeper) throws GitAPIException, IOException {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(request.remoteUri(), "remoteUri");
        String fetchRef = request.fetchRef();
        if (fetchRef != null && !FETCH_REF.matcher(fetchRef).matches()) {
            throw new IllegalArgumentException("fetch ref is not a pull request head ref: " + fetchRef);
        }
        GitCredential credential = Objects.requireNonNull(request.credential(), "credential");
        if (request.shallow()) {
            populateShallow(request);
            return;
        }
        try (Git git = Git.cloneRepository()
                .setURI(request.remoteUri())
                .setDirectory(request.workspace().toFile())
                .setNoCheckout(true)
                .setCredentialsProvider(new UsernamePasswordCredentialsProvider(
                        credential.username(), credential.secret()))
                .call()) {
            if (fetchRef != null) fetchPullRef(git, request, sleeper);
            checkoutAndConfigure(git, request);
        }
    }

    /** A review run's clone: an empty repository, the shallow fetches, then the same checkout as a full clone. */
    private static void populateShallow(CloneRequest request)
            throws GitAPIException, IOException {
        try (Git git = Git.init().setDirectory(request.workspace().toFile()).call()) {
            try {
                git.remoteAdd().setName(REMOTE).setUri(new URIish(request.remoteUri())).call();
            } catch (URISyntaxException bad) {
                throw new IllegalArgumentException("the remote URI does not parse: " + bad.getMessage(), bad);
            }
            fetchShallow(git, request);
            checkoutAndConfigure(git, request);
        }
    }

    /**
     * The pull request's head and target branch at the request's depth, deeper until {@link #whole} holds, and past
     * {@value #MAX_SHALLOW_DEPTH} every branch whole. A head branch the forge no longer has (a reply after the branch
     * was deleted) refuses the first fetch; then every branch is fetched whole, as a full clone would have, and the
     * base commit may still be on the target.
     */
    private static void fetchShallow(Git git, CloneRequest request) throws GitAPIException, IOException {
        List<RefSpec> branches = shallowBranches(request);
        int depth = request.shallowDepth();
        try {
            fetchOf(git, request, branches).setDepth(depth).call();
        } catch (TransportException refused) {
            fetchEverything(git, request);
            return;
        }
        while (!whole(git.getRepository(), request)) {
            if (depth >= MAX_SHALLOW_DEPTH) {
                fetchEverything(git, request);
                return;
            }
            depth = Math.min(depth * DEEPEN_FACTOR, MAX_SHALLOW_DEPTH);
            fetchOf(git, request, branches).setDepth(depth).call();
        }
    }

    /** Every branch with the whole history: what a full clone holds. */
    private static void fetchEverything(Git git, CloneRequest request) throws GitAPIException, IOException {
        boolean cut = !git.getRepository().getObjectDatabase().getShallowCommits().isEmpty();
        fetchOf(git, request, List.of(new RefSpec("+" + Constants.R_HEADS + "*:" + Constants.R_REMOTES + REMOTE + "/*")))
                .setUnshallow(cut).call();
    }

    /** The target branch, and the head's branch unless it is the target itself. */
    private static List<RefSpec> shallowBranches(CloneRequest request) {
        List<RefSpec> specs = new ArrayList<>();
        specs.add(branchSpec(request.baseBranch()));
        if (!request.branch().equals(request.baseBranch())) specs.add(branchSpec(request.branch()));
        return specs;
    }

    private static RefSpec branchSpec(String branch) {
        return new RefSpec("+" + Constants.R_HEADS + branch + ":" + Constants.R_REMOTES + REMOTE + "/" + branch);
    }

    private static FetchCommand fetchOf(Git git, CloneRequest request, List<RefSpec> specs) {
        GitCredential credential = request.credential();
        return git.fetch().setRemote(REMOTE).setRefSpecs(specs).setTagOpt(TagOpt.NO_TAGS)
                .setTimeout(FETCH_TIMEOUT_SECONDS)
                .setCredentialsProvider(new UsernamePasswordCredentialsProvider(
                        credential.username(), credential.secret()));
    }

    /**
     * Whether the agent's diffs read what a full clone would give: the base commit is here, the target branch has a
     * merge base with it, and no commit above that merge base, on either side, lost its parents to the depth. A cut
     * commit there could hide the true merge base and make a wrong one look right, so any cut one means deeper.
     */
    static boolean whole(Repository repository, CloneRequest request) throws IOException {
        ObjectId base = repository.resolve(request.baseCommit());
        Ref target = repository.exactRef(Constants.R_REMOTES + REMOTE + "/" + request.baseBranch());
        if (base == null || target == null || !repository.getObjectDatabase().has(base)) return false;
        Set<ObjectId> cut = repository.getObjectDatabase().getShallowCommits();
        try {
            RevCommit mergeBase;
            try (RevWalk walk = new RevWalk(repository)) {
                walk.setRevFilter(RevFilter.MERGE_BASE);
                walk.markStart(walk.parseCommit(base));
                walk.markStart(walk.parseCommit(target.getObjectId()));
                mergeBase = walk.next();
            }
            if (mergeBase == null) return false;
            try (RevWalk walk = new RevWalk(repository)) {
                walk.markStart(walk.parseCommit(base));
                walk.markStart(walk.parseCommit(target.getObjectId()));
                walk.markUninteresting(walk.parseCommit(mergeBase));
                for (RevCommit above : walk) {
                    if (cut.contains(above)) return false;
                }
            }
            return true;
        } catch (MissingObjectException beyondTheDepth) {
            return false;
        }
    }

    /** Checks the base out on the new branch, sets the committer identity and drops the remote. */
    private static void checkoutAndConfigure(Git git, CloneRequest request) throws GitAPIException, IOException {
        // resolve() turns ANY full 40-hex string into an ObjectId without looking it up, so the
        // existence check has to be explicit; only an abbreviation is looked up on the way.
        ObjectId base = git.getRepository().resolve(request.baseCommit());
        if (base == null || !git.getRepository().getObjectDatabase().has(base)) {
            throw new IllegalArgumentException("base commit " + request.baseCommit()
                    + " is not reachable from any branch of the remote");
        }
        // Point HEAD at the new branch FIRST, then fill the empty workspace from it.
        //
        // The obvious `checkout -b branch startPoint` cannot be used here, and the reason is not
        // obvious: the clone above left no working tree and an EMPTY INDEX, with HEAD still on
        // the remote's default branch. JGit's checkout is then a TWO-WAY merge from that
        // branch's tree to the target's, and a path present in both with different content reads
        // as a local edit it must not silently overwrite — so it refuses the whole checkout.
        //
        // Nothing catches this while the target is a commit ON the default branch, because then
        // the two trees agree. A FIX run is the case that is not: it starts at a pull request's
        // own head (ADR-040), so the first file that pull request EDITS conflicts. In production
        // that surfaced as the init container exiting 1 with CLONE_FAILED, naming the edited
        // file and not the added one beside it.
        //
        // `setForced(true)` does NOT fix it — in JGit that forces the ref update, not the
        // working-tree overwrite. Reset does: with HEAD already on the branch, it is a ONE-WAY
        // checkout that writes the index and work tree from the target, with no prior state to
        // conflict against. That is exactly the situation — the workspace is empty.
        git.branchCreate().setName(request.branch()).setStartPoint(base.name()).setForce(true).call();
        git.getRepository().updateRef(Constants.HEAD).link(Constants.R_HEADS + request.branch());
        git.reset().setMode(ResetCommand.ResetType.HARD).call();

        StoredConfig config = git.getRepository().getConfig();
        config.setString("user", null, "name", request.authorName());
        config.setString("user", null, "email", request.authorEmail());
        config.save();

        if (request.baseBranch() != null) keepBase(git.getRepository(), request.baseBranch());
        git.remoteRemove().setRemoteName("origin").call();
    }
}
