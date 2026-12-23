package dev.codespire.workspace;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.errors.IncorrectObjectTypeException;
import org.eclipse.jgit.errors.MissingObjectException;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectLoader;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.revwalk.filter.RevFilter;
import org.eclipse.jgit.storage.file.WindowCacheConfig;
import org.eclipse.jgit.transport.PushResult;
import org.eclipse.jgit.transport.RefSpec;
import org.eclipse.jgit.transport.RemoteRefUpdate;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.eclipse.jgit.util.io.DisabledOutputStream;

import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.Channels;
import java.nio.channels.SeekableByteChannel;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The publisher's own pristine clone of the repository.
 *
 * <p><b>It never reads the agent's workspace and never checks out a working tree.</b> Agent work
 * arrives only as a git bundle — objects and refs, carrying no config and no hooks — so nothing the
 * agent authored can execute here, and nothing it authored becomes a file on this disk. That is what
 * makes it safe for this process to hold a write credential (ADR-039).
 *
 * <p>That claim survived review, and is worth keeping. It is also not the whole risk: the shared
 * {@code /handoff} directory is writable by the running agent, so the bundle is a moving target
 * until it is copied out of the agent's reach — see {@link #fetchBundle}.
 */
public final class PublishRepo implements AutoCloseable {

    private static final String BUNDLE_REF = "refs/bundle/head";

    private static final String ORIGIN = "origin";

    /**
     * Rename detection compares every added blob against every deleted one, so it is quadratic in a
     * number an agent chooses. JGit's default limit is 400 (160,000 similarity scans) over blobs up
     * to {@code core.bigFileThreshold}, single-threaded, in a sidecar with a wall clock.
     */
    private static final int RENAME_LIMIT = 100;

    private static final int BIG_FILE_THRESHOLD_BYTES = 1 << 20;

    private final Git git;

    private final Path directory;

    private final Path privateStore;

    private PublishRepo(Git git, Path directory, Path privateStore) {
        this.git = git;
        this.directory = directory;
        this.privateStore = privateStore;
    }

    /** A BARE clone: no working tree exists, so none can be written into. */
    public static PublishRepo cloneBranch(String remoteUri, String branch, Path dir,
                                          GitCredential credential) throws GitAPIException, IOException {
        Git git = Git.cloneRepository()
                .setURI(remoteUri)
                .setDirectory(dir.toFile())
                .setBare(true)
                .setBranch(branch)
                .setCredentialsProvider(provider(credential))
                .call();
        return new PublishRepo(git, dir, Files.createTempDirectory("spire-publish-"));
    }

    /**
     * Copies the agent's bundle out of its reach, then fetches the single ref it offers.
     *
     * <p><b>The copy is the security boundary, not a convenience.</b> {@code /handoff} is
     * read-write to the concurrently running agent, and the handoff protocol replaces a bundle by
     * renaming over its name — which swaps the inode. Checking {@code Files.size()} and then opening
     * the path again is therefore a time-of-check/time-of-use race (CWE-367): a 16-byte bundle
     * passes the cap, is replaced with a 10 GB one, and the fetch reads the replacement. Copying
     * once, with the ceiling enforced <em>during</em> the copy, removes the race because the agent
     * cannot reach the copy.
     *
     * @return the sha the bundle's single ref resolved to
     * @throws BundleTooLargeException  during the copy, so an oversized bundle is never fully read
     * @throws AmbiguousBundleException when the bundle offers more than one ref
     */
    public String fetchBundle(Path bundle, long maxBytes) throws GitAPIException, IOException {
        Path copy = copyOutOfReach(bundle, maxBytes);
        String ref = soleRefOf(copy);

        git.fetch()
                .setRemote(copy.toAbsolutePath().toString())
                .setRefSpecs(new RefSpec("+" + ref + ":" + BUNDLE_REF))
                .call();

        Ref fetched = git.getRepository().getRefDatabase().exactRef(BUNDLE_REF);
        if (fetched == null || fetched.getObjectId() == null) {
            throw new IOException("fetching " + ref + " from the bundle wrote no ref");
        }
        return fetched.getObjectId().name();
    }

    /**
     * A private copy, refused the moment it exceeds the cap.
     *
     * <p>The path must be a REGULAR FILE, checked without following symlinks. The agent names this
     * inode, and JGit picks its transport by inspecting the target: a directory that happens to be a
     * git repository selects the local transport, which reads agent-authored config and follows
     * {@code objects/info/alternates}, instead of the bundle transport. A symlink points the read at
     * any path the publisher can reach.
     *
     * <p><b>The check and the open are not one operation, so the open must not follow links on its
     * own account.</b> This path lives on {@code /handoff}, which the agent writes, and the two
     * calls are two syscalls: a rename-over in between made {@code Files.newInputStream} — which
     * FOLLOWS symlinks — copy an arbitrary file the publisher can read, and its own
     * {@code /proc/self/environ} carries the git secret. {@link #openWithoutFollowing} closes that
     * by refusing a link at the open itself, so winning the race gains nothing.
     *
     * <p>What remains, stated rather than implied: a FIFO substituted after the attribute check
     * still opens, and a read from one with no writer blocks. That is a hang bounded by the run's
     * wall clock, not a disclosure, and NIO cannot express a non-blocking open.
     */
    private Path copyOutOfReach(Path bundle, long maxBytes) throws IOException {
        return copyOutOfReach(bundle, privateStore, maxBytes);
    }

    /** The same copy into a caller's private store, so a checkpoint import reads bundles the same way (M4). */
    static Path copyOutOfReach(Path bundle, Path store, long maxBytes) throws IOException {
        BasicFileAttributes attributes =
                Files.readAttributes(bundle, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile()) {
            throw new IOException("handoff bundle is not a regular file: " + bundle.getFileName());
        }

        Path copy = store.resolve("incoming.bundle");
        long copied = 0;
        byte[] buffer = new byte[8192];
        try (InputStream in = Channels.newInputStream(openWithoutFollowing(bundle));
             OutputStream out = Files.newOutputStream(copy,
                     StandardOpenOption.CREATE,
                     StandardOpenOption.TRUNCATE_EXISTING,
                     StandardOpenOption.WRITE)) {
            int read;
            while ((read = in.read(buffer)) > 0) {
                copied += read;
                if (copied > maxBytes) {
                    // Refused DURING the read: an object bomb is never fully materialised, and the
                    // cap bounds bytes actually consumed rather than a size the agent could restate.
                    throw new BundleTooLargeException(copied, maxBytes);
                }
                out.write(buffer, 0, read);
            }
        }
        return copy;
    }

    /**
     * Opens a file for reading and refuses a symlink in the SAME operation.
     *
     * <p>{@code Set.of}, not {@code EnumSet.of}: {@link StandardOpenOption} and
     * {@link LinkOption} are two different enums, so the enum-set form does not compile. Both
     * implement {@code OpenOption}, which is what this set is.
     *
     * <p>Package-private so a test can drive the open ALONE. Routing a test through
     * {@link #fetchBundle} would be satisfied by the attribute check that runs before it, and so
     * would pass with this open still following links.
     *
     * @throws IOException if the path is a symlink, a directory, or unreadable
     */
    static SeekableByteChannel openWithoutFollowing(Path file) throws IOException {
        return Files.newByteChannel(file, Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS));
    }

    /**
     * The one ref the bundle offers, refused before a single object is fetched.
     *
     * <p>A refspec cannot do this job. What a bundle advertises depends on how it was created:
     * {@code git bundle create f base..HEAD} names its ref {@code HEAD}, not
     * {@code refs/heads/<branch>}, so a {@code +refs/heads/*} refspec matches nothing — and
     * {@code fetch()} then returns NORMALLY with zero tracking updates, leaving an empty ref
     * database and no error to notice.
     */
    static String soleRefOf(Path bundle) throws GitAPIException, IOException {
        List<Ref> offered = new ArrayList<>(Git.lsRemoteRepository()
                .setRemote(bundle.toAbsolutePath().toString())
                .setHeads(false)
                .setTags(false)
                .call());
        offered.sort(Comparator.comparing(Ref::getName));

        if (offered.isEmpty()) {
            throw new EmptyBundleException(bundle.getFileName().toString());
        }
        if (offered.size() > 1) {
            // "Take the first ref" is not a decision — it is an ordering accident of the ref
            // database, and the branch that won would be the one nobody chose.
            throw new AmbiguousBundleException(offered.stream().map(Ref::getName).toList());
        }
        return offered.getFirst().getName();
    }

    /**
     * {@link #changesSince(String, String)} for a land fix that merged its pull request's base (M4 slice 7a).
     *
     * <p>Merging the base into the item branch shows every base change since divergence, so a workflow edited on
     * the base would refuse the fix's push. A path whose tip entry equals its entry at {@code mergedBaseTip}, blob
     * AND mode, or which both lack, is the base's and is dropped; anything the agent changed beyond that stays
     * for the gate. The tip must be an ancestor of {@code sha}: otherwise it could name any commit and excuse
     * paths the base never brought. {@code mergedBaseTip} comes from the orchestrator's permit, never from the
     * workspace. Null is the two-argument behaviour.
     *
     * <p>A diff against the approved head shows only what differs from it, and after a base merge that is not
     * what landing changes: an agent that puts back the approved head's workflow, or deletes one the base added,
     * leaves no entry while the landing reverts the base. So the paths {@link #landingChanges} finds are judged
     * too, landing on {@code mergedBaseTip}.
     *
     * @throws BaseTipUnavailableException when the tip is missing or not merged into {@code sha}
     */
    public ChangeSet changesSince(String baseCommit, String sha, String mergedBaseTip) throws IOException {
        return changesSince(baseCommit, sha, new BaseTips(mergedBaseTip, mergedBaseTip));
    }

    /**
     * The base tips a land fix is judged against: {@code merged} is the tip its permit says it merged, which excuses
     * the paths that tip brought; {@code landing} is the tip the landing is judged on. Either may be null.
     */
    public record BaseTips(String merged, String landing) {}

    /**
     * {@link #changesSince(String, String, String)} with the landing judged on {@code tips.landing()}, which may be
     * set when {@code tips.merged()} is not. A fix that carries no base tip excuses nothing, but its agent can still
     * merge the base and revert it; the publisher then lands it on the base as its own clone holds it. A null
     * landing tip judges no landing.
     *
     * @throws BaseTipUnavailableException when a tip is missing, the merged tip is not merged into {@code sha}, or
     *         {@code sha} shares no history with the landing tip
     */
    public ChangeSet changesSince(String baseCommit, String sha, BaseTips tips) throws IOException {
        List<ChangedPath> agents = new ArrayList<>(tips.merged() == null
                ? changesSince(baseCommit, sha).paths()
                : excludingTheBase(baseCommit, sha, tips.merged()));
        if (tips.landing() != null) {
            // Paths already judged are not repeated.
            Set<String> seen = new HashSet<>();
            agents.forEach(path -> seen.add(path.path()));
            for (ChangedPath path : landingChanges(baseCommit, sha, tips.landing())) {
                if (seen.add(path.path())) {
                    agents.add(path);
                }
            }
        }
        return new ChangeSet(agents);
    }

    /** The paths changed since {@code baseCommit} that the merge of {@code mergedBaseTip} did not bring. */
    private List<ChangedPath> excludingTheBase(String baseCommit, String sha, String mergedBaseTip)
            throws IOException {
        ChangeSet changes = changesSince(baseCommit, sha);
        Repository repo = git.getRepository();
        List<ChangedPath> agents = new ArrayList<>();
        try (RevWalk walk = new RevWalk(repo)) {
            RevCommit tip = walk.parseCommit(ObjectId.fromString(sha));
            RevCommit base = baseTip(walk, mergedBaseTip);
            if (!walk.isMergedInto(base, tip)) {
                throw new BaseTipUnavailableException("the merged base tip " + mergedBaseTip
                        + " is not an ancestor of " + sha);
            }
            for (ChangedPath path : changes.paths()) {
                if (!sameEntry(path.path(), tip, base)) {
                    agents.add(path);
                }
            }
        }
        return agents;
    }

    /** A file the merge gave marks is a text file under this size: JGit merges nothing larger as text. */
    private static final int MARKED_FILE_MAX_BYTES = 50 * 1024 * 1024;

    /**
     * The files of {@code sha} that still hold a conflict mark of the init's merge of {@code mergedBaseTip}
     * ({@link BaseMerge}). Only files that differ from both sides are read: a side's own file holds no such mark.
     *
     * @throws BaseTipUnavailableException when the tip is not in this clone
     */
    public List<String> conflictMarksLeft(String approved, String sha, String mergedBaseTip) throws IOException {
        Repository repo = git.getRepository();
        List<String> left = new ArrayList<>();
        try (RevWalk walk = new RevWalk(repo); TreeWalk tree = new TreeWalk(repo)) {
            tree.setRecursive(true);
            tree.addTree(walk.parseCommit(ObjectId.fromString(approved)).getTree());
            tree.addTree(baseTip(walk, mergedBaseTip).getTree());
            tree.addTree(walk.parseCommit(ObjectId.fromString(sha)).getTree());
            while (tree.next()) {
                FileMode mode = tree.getFileMode(2);
                ObjectId file = tree.getObjectId(2);
                boolean regular = FileMode.REGULAR_FILE.equals(mode) || FileMode.EXECUTABLE_FILE.equals(mode);
                if (!regular || file.equals(tree.getObjectId(0)) || file.equals(tree.getObjectId(1))) {
                    continue;
                }
                ObjectLoader blob = repo.open(file);
                if (blob.getSize() <= MARKED_FILE_MAX_BYTES
                        && BaseMerge.hasMarks(blob.getBytes(MARKED_FILE_MAX_BYTES), mergedBaseTip)) {
                    left.add(tree.getPathString());
                }
            }
        }
        return left;
    }

    /**
     * The sha {@code refs/heads/<branch>} points at in this clone, or empty when the clone has no such branch.
     *
     * <p>The clone fetched every branch of the remote, so a land fix's publisher holds its pull request's base
     * as the forge had it at clone time, read by this process rather than by anything in the workspace.
     */
    public Optional<String> localHead(String branch) throws IOException {
        Ref ref = git.getRepository().getRefDatabase().exactRef(Constants.R_HEADS + branch);
        return ref == null || ref.getObjectId() == null ? Optional.empty() : Optional.of(ref.getObjectId().name());
    }

    /**
     * The paths landing {@code sha} on {@code landingTip} changes, except where landing the approved head would
     * have made the same change. Landing changes a path when {@code sha}'s entry differs from the entry at their
     * merge base. The approved head was gated and approved, so a path it changes and {@code sha} leaves as the
     * approved head has it is not the agent's; every other landing change is.
     */
    private List<ChangedPath> landingChanges(String approved, String sha, String landingTip) throws IOException {
        Repository repo = git.getRepository();
        RevCommit head;
        RevCommit approvedHead;
        RevCommit headLandsFrom;
        RevCommit approvedLandsFrom;
        try (RevWalk walk = new RevWalk(repo)) {
            head = walk.parseCommit(ObjectId.fromString(sha));
            approvedHead = walk.parseCommit(ObjectId.fromString(approved));
            RevCommit target = baseTip(walk, landingTip);
            headLandsFrom = mergeBase(repo, head, target);
            approvedLandsFrom = mergeBase(repo, approvedHead, target);
        }
        List<ChangedPath> landing = new ArrayList<>();
        for (ChangedPath path : changesSince(headLandsFrom.name(), sha).paths()) {
            boolean approvedLanding = sameEntry(path.path(), head, approvedHead)
                    && !sameEntry(path.path(), approvedHead, approvedLandsFrom);
            if (!approvedLanding) {
                landing.add(path);
            }
        }
        return landing;
    }

    /** The commit landing {@code head} on {@code target} merges from; none means nothing can be judged. */
    private static RevCommit mergeBase(Repository repo, RevCommit head, RevCommit target) throws IOException {
        try (RevWalk walk = new RevWalk(repo)) {
            walk.setRevFilter(RevFilter.MERGE_BASE);
            walk.markStart(walk.parseCommit(head));
            walk.markStart(walk.parseCommit(target));
            RevCommit base = walk.next();
            if (base == null) {
                throw new BaseTipUnavailableException(head.name() + " shares no history with the base tip "
                        + target.name());
            }
            return base;
        }
    }

    private static RevCommit baseTip(RevWalk walk, String mergedBaseTip) throws IOException {
        try {
            return walk.parseCommit(ObjectId.fromString(mergedBaseTip));
        } catch (MissingObjectException | IncorrectObjectTypeException | IllegalArgumentException missing) {
            throw new BaseTipUnavailableException("the merged base tip " + mergedBaseTip
                    + " is not in this repository: " + missing.getMessage());
        }
    }

    /** Whether {@code path} has the same blob and mode in both commits, or is absent from both. */
    private boolean sameEntry(String path, RevCommit tip, RevCommit base) throws IOException {
        Repository repo = git.getRepository();
        try (TreeWalk atTip = TreeWalk.forPath(repo, path, tip.getTree());
             TreeWalk atBase = TreeWalk.forPath(repo, path, base.getTree())) {
            if (atTip == null || atBase == null) {
                return atTip == null && atBase == null;
            }
            return atTip.getObjectId(0).equals(atBase.getObjectId(0))
                    && atTip.getFileMode(0).equals(atBase.getFileMode(0));
        }
    }

    /**
     * The sha {@code refs/heads/<branch>} points at on the remote now, or empty when the branch does not exist.
     *
     * <p>Read immediately before a land fix's push (M4 slice 7a), so a branch a person moved after approval is
     * refused by name. The non-force push is the second guard.
     */
    public Optional<String> remoteHead(String branch, GitCredential credential) throws GitAPIException {
        String ref = Constants.R_HEADS + branch;
        for (Ref advertised : git.lsRemote().setRemote(ORIGIN).setHeads(true)
                .setCredentialsProvider(provider(credential)).call()) {
            if (advertised.getName().equals(ref) && advertised.getObjectId() != null) {
                return Optional.of(advertised.getObjectId().name());
            }
        }
        return Optional.empty();
    }

    /**
     * Every path changed between {@code baseCommit} and {@code sha}, renames on both sides.
     *
     * <p>Uses {@link DiffFormatter} rather than {@code git.diff()} because rename detection lives
     * there and nowhere else. <b>Rename detection is off by default, and without it the RENAME
     * branch is unreachable:</b> a 100% rename arrives as an unrelated ADD plus DELETE, so
     * {@link ChangeKind#RENAMED_FROM} and {@link ChangeKind#RENAMED_TO} could never be produced,
     * and the push gate's rename case would be testable only against fixtures no real diff can
     * generate. Measured, not assumed: with detection off, deleting the RENAME branch broke no test.
     *
     * <p>Every path is checked before it is returned. The fetch does not run {@code fsck}, so a tree
     * can carry {@code ..} segments, an absolute path, a backslash or a NUL — entries a glob written
     * as {@code .github/workflows/**} does not match but a checkout on the forge would honour. A
     * path the gate cannot reason about is refused here rather than judged there.
     */
    public ChangeSet changesSince(String baseCommit, String sha) throws IOException {
        Repository repo = git.getRepository();
        try (RevWalk walk = new RevWalk(repo);
             DiffFormatter diff = new DiffFormatter(DisabledOutputStream.INSTANCE)) {

            diff.setRepository(repo);
            diff.setDetectRenames(true);
            diff.getRenameDetector().setRenameLimit(RENAME_LIMIT);
            diff.getRenameDetector().setBigFileThreshold(BIG_FILE_THRESHOLD_BYTES);
            diff.getRenameDetector().setSkipContentRenamesForBinaryFiles(true);

            List<ChangedPath> paths = new ArrayList<>();
            for (DiffEntry entry : diff.scan(
                    walk.parseCommit(ObjectId.fromString(baseCommit)).getTree(),
                    walk.parseCommit(ObjectId.fromString(sha)).getTree())) {
                // The mode of the side the path comes from. A DELETE has no new mode, and a
                // rename has one on each side — a file renamed onto a symlink and a symlink
                // renamed onto a file are different facts, and the gate judges both sides.
                switch (entry.getChangeType()) {
                    case ADD -> paths.add(safe(entry.getNewPath(), ChangeKind.ADDED, entry.getNewMode()));
                    case MODIFY -> paths.add(safe(entry.getNewPath(), ChangeKind.MODIFIED, entry.getNewMode()));
                    case DELETE -> paths.add(safe(entry.getOldPath(), ChangeKind.DELETED, entry.getOldMode()));
                    case RENAME -> {
                        // BOTH sides. A rename INTO a protected path is the obvious evasion, and a
                        // rename OUT of one deletes it.
                        paths.add(safe(entry.getOldPath(), ChangeKind.RENAMED_FROM, entry.getOldMode()));
                        paths.add(safe(entry.getNewPath(), ChangeKind.RENAMED_TO, entry.getNewMode()));
                    }
                    // A COPY leaves the source untouched, so reporting RENAMED_FROM for it would
                    // assert a move that did not happen — and the gate refuses either side of a
                    // rename, so copying a workflow to docs/example.yml would kill a run that
                    // changed no CI at all. It is an addition, and only the new path is new.
                    case COPY -> paths.add(safe(entry.getNewPath(), ChangeKind.ADDED, entry.getNewMode()));
                }
            }
            return new ChangeSet(paths);
        }
    }

    /**
     * Pushes the gated sha, and fails when the forge refused it.
     *
     * <p><b>{@code PushCommand.call()} does not throw on rejection.</b> It answers per-ref
     * {@link RemoteRefUpdate.Status} values that the first version of this method discarded, so a
     * non-fast-forward, an authentication failure, and a pre-receive hook refusal all returned the
     * ref name as though the push had happened. That silently defeats the forge-side ruleset
     * RUN-TOPOLOGY §6.3 recommends as the second layer of defence — and it falsifies the
     * checkpointing guarantee, because a run whose every checkpoint reported success while the
     * branch stood still loses all of it when the pod dies.
     *
     * <p>Call ONLY after the push gate has passed.
     *
     * @return the pushed ref
     * @throws PushRefusedException when any ref update was refused, or when none was attempted
     */
    public String pushRef(String sha, String branch, GitCredential credential)
            throws GitAPIException {
        Iterable<PushResult> results = git.push()
                .setRemote(ORIGIN)
                .setRefSpecs(new RefSpec(sha + ":refs/heads/" + branch))
                .setCredentialsProvider(provider(credential))
                .call();

        List<String> refused = new ArrayList<>();
        boolean attempted = false;
        boolean nonFastForward = false;
        for (PushResult result : results) {
            for (RemoteRefUpdate update : result.getRemoteUpdates()) {
                attempted = true;
                if (!accepted(update.getStatus())) {
                    nonFastForward |= update.getStatus() == RemoteRefUpdate.Status.REJECTED_NONFASTFORWARD;
                    refused.add(update.getRemoteName() + ": " + update.getStatus()
                            + (update.getMessage() == null ? "" : " (" + update.getMessage() + ")"));
                }
            }
        }
        if (!attempted) {
            // An empty result is not a successful push; it is a push that never happened.
            throw new PushRefusedException(List.of("no ref update was attempted"));
        }
        if (!refused.isEmpty()) {
            throw nonFastForward ? PushRefusedException.branchMoved(refused) : PushRefusedException.refused(refused);
        }
        return "refs/heads/" + branch;
    }

    private static boolean accepted(RemoteRefUpdate.Status status) {
        return status == RemoteRefUpdate.Status.OK || status == RemoteRefUpdate.Status.UP_TO_DATE;
    }

    /**
     * A path safe for the push gate to reason about.
     *
     * <p>Refused rather than sanitised: a normalised path is a different path, and quietly matching
     * a glob against something the forge will not write is how a gate comes to disagree with the
     * repository it protects.
     */
    private static ChangedPath safe(String path, ChangeKind kind, FileMode mode) {
        if (path == null || path.isBlank() || "/dev/null".equals(path)) {
            throw new UnsafeTreePathException(String.valueOf(path));
        }
        if (path.startsWith("/") || path.contains("\\") || path.indexOf('\0') >= 0
                || path.indexOf('\n') >= 0 || path.indexOf('\r') >= 0) {
            // git permits a newline in a path; the read model joins blocked paths on '\n', so one
            // would split into two on the way back out and misreport what the gate refused.
            throw new UnsafeTreePathException(path);
        }
        for (String segment : path.split("/", -1)) {
            if (segment.equals("..") || segment.equals(".")) {
                throw new UnsafeTreePathException(path);
            }
        }
        // GITLINK too: a submodule entry at or above a protected directory redirects what a
        // forge reads there just as a symlink does, and `actions/checkout submodules:true`
        // fetches it. Adding a NEW submodule needs a .gitmodules edit, which the floor already
        // refuses, so this is defence in depth rather than a hole -- but the floor exists
        // precisely because one layer is not enough.
        return new ChangedPath(path, kind,
                FileMode.SYMLINK.equals(mode) || FileMode.GITLINK.equals(mode));
    }

    /**
     * Whether an object is present in this repository's store.
     *
     * <p>Exists so a test can assert that a REFUSED bundle wrote nothing, which is the only honest
     * way to prove it: the assertion this replaced asked whether a diff of the base against itself
     * was empty, which is true whatever the fetch did.
     */
    public boolean hasObject(String sha) throws IOException {
        return git.getRepository().getObjectDatabase().has(ObjectId.fromString(sha));
    }

    /**
     * Whether {@code sha} is {@code start} or descends from it (M4 slice 3, A2). A start this store does not hold is no
     * ancestor: a checkpoint that extends a plan step's start carries it, because every bundle covers the whole chain.
     */
    public boolean descendsFrom(String sha, String start) throws IOException {
        Repository repo = git.getRepository();
        if (!repo.getObjectDatabase().has(ObjectId.fromString(start))) {
            return false;
        }
        try (RevWalk walk = new RevWalk(repo)) {
            return walk.isMergedInto(walk.parseCommit(ObjectId.fromString(start)), walk.parseCommit(ObjectId.fromString(sha)));
        }
    }

    public Path path() {
        return directory;
    }

    private static UsernamePasswordCredentialsProvider provider(GitCredential credential) {
        return credential == null
                ? null
                : new UsernamePasswordCredentialsProvider(credential.username(), credential.secret());
    }

    /**
     * Releases the repository, its open pack files, and the private bundle store.
     *
     * <p>{@code Git.close()} alone is not enough. Reading objects — which every push does — leaves
     * the pack open in JGit's object database, and the handle outlives the {@code Git} object. On
     * Linux that is an invisible descriptor leak; on Windows the directory then cannot be deleted at
     * all, which is how it was noticed.
     *
     * <p>Deliberately NOT {@code new WindowCacheConfig().install()}, which the first version used.
     * That reconfigures a single JVM-wide static cache: closing one repository would evict every
     * other repository's windows and silently discard any tuned configuration, unrecoverably. It
     * happened to be safe only because a publisher container handles one run.
     */
    @Override
    public void close() {
        Repository repo = git.getRepository();
        repo.getObjectDatabase().close();
        git.close();
        deleteRecursively(privateStore);
    }

    /**
     * Releases JGit's cached pack windows for EVERY repository in this JVM.
     *
     * <p>Separate from {@link #close()}, and named for what it really does, because JGit offers no
     * narrower option: {@code WindowCache} lives in an {@code internal} package whose only public
     * mutator is the static {@code reconfigure}, and its per-pack purge is package-private. So the
     * choice is a JVM-wide reset or a leaked descriptor, and hiding a JVM-wide reset inside
     * {@code close()} would mean one repository's cleanup silently evicting another's windows and
     * discarding any tuned configuration.
     *
     * <p>Call it when a process is finished with git entirely, or when the repository DIRECTORY must
     * be deletable afterwards. Closing the repository is not sufficient for that: reading objects
     * leaves the pack open in the cache, which on Linux is an invisible descriptor leak and on
     * Windows makes the directory undeletable — which is how it was found.
     *
     * <p>The publisher runs one repository per container, so calling this at exit costs nothing.
     */
    public static void releaseAllPackWindows() {
        new WindowCacheConfig().install();
    }

    private static void deleteRecursively(Path root) {
        if (!Files.exists(root)) {
            return;
        }
        try (java.util.stream.Stream<Path> walk = Files.walk(root)) {
            Iterator<Path> deepestFirst = walk.sorted(Comparator.reverseOrder()).iterator();
            while (deepestFirst.hasNext()) {
                Files.deleteIfExists(deepestFirst.next());
            }
        } catch (IOException e) {
            throw new UncheckedIOException("could not clear the private bundle store " + root, e);
        }
    }
}
