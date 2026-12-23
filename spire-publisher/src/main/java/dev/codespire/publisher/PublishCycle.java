package dev.codespire.publisher;

import dev.codespire.workspace.AmbiguousBundleException;
import dev.codespire.workspace.BaseTipUnavailableException;
import dev.codespire.workspace.BundleTooLargeException;
import dev.codespire.workspace.ChangeSet;
import dev.codespire.workspace.EmptyBundleException;
import dev.codespire.workspace.GitCredential;
import dev.codespire.workspace.PathGlob;
import dev.codespire.workspace.PublishRepo;
import dev.codespire.workspace.PushDecision;
import dev.codespire.workspace.PushGate;
import dev.codespire.workspace.PushRefusedException;
import dev.codespire.workspace.UnsafeTreePathException;
import org.eclipse.jgit.api.errors.GitAPIException;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * What happens to one bundle: fetch it, diff it, gate it, push it, say so.
 *
 * <p>Extracted from {@code PublisherMain} so it can be driven against a real local origin without a
 * container, an image or a daemon. The loop around it is trivial; this is the part with decisions
 * in it, and the part where getting the ORDER wrong is silent — gating after pushing would still
 * report a refusal, having already published the thing it refused.
 */
public final class PublishCycle {

    private final PublishRepo repo;

    private final String baseCommit;
    private final String branch;

    /** Compiled once here; PublisherConfig already refused a glob the gate cannot apply. */
    private final List<PathGlob> profile;

    private final long bundleMaxBytes;

    private final GitCredential credential;

    private final OutcomeWriter outcome;

    private final PublicationPolicy publication;

    private final String landingBranch;
<<<<<<< HEAD

    private ReviewPush.Remote remote;
    private ReviewPush.Pause pause = Thread::sleep;

=======
>>>>>>> spire-base-9cc382123615478a8ed22d7093a4ddde61ea5a86
    private boolean published;
<<<<<<< HEAD
    private boolean pushFailed;

=======
    private String checkpoint;
>>>>>>> spire-base-9cc382123615478a8ed22d7093a4ddde61ea5a86
    /** Whether any bundle reached this cycle, readable or not: only a run with none may be reported empty. */
    private boolean bundleSeen;

    private final MergeResolution merge;

    public PublishCycle(PublishRepo repo, String baseCommit, String branch, List<String> profileGlobs,
                        long bundleMaxBytes, GitCredential credential, OutcomeWriter outcome) {
        this(repo, baseCommit, branch, profileGlobs, bundleMaxBytes, credential, outcome,
                PublicationPolicy.automatic());
    }

    PublishCycle(PublishRepo repo, String baseCommit, String branch, List<String> profileGlobs,
                 long bundleMaxBytes, GitCredential credential, OutcomeWriter outcome,
                 PublicationPolicy publication) {
        this(repo, baseCommit, branch, profileGlobs, bundleMaxBytes, credential, outcome, publication, null);
    }

    /**
     * {@code landingBranch} is the pull request destination an existing-branch push lands on, or null when the
     * push opens a new branch. With it the gate also judges what landing the head changes.
     */
    PublishCycle(PublishRepo repo, String baseCommit, String branch, List<String> profileGlobs,
                 long bundleMaxBytes, GitCredential credential, OutcomeWriter outcome,
                 PublicationPolicy publication, String landingBranch) {
        // A read-only run publishes nothing (M4 slice 3): its executable never builds a cycle, and this refusal keeps
        // a future wiring mistake from reaching the push below with that policy.
        if (publication.mode() == PublicationPolicy.Mode.READ_ONLY) {
            throw new IllegalArgumentException("A read-only publisher never pushes, so it has no publish cycle");
        }
        this.repo = repo;
        this.baseCommit = baseCommit;
        this.branch = branch;
        this.profile = PathGlob.compileAll(profileGlobs);
        this.bundleMaxBytes = bundleMaxBytes;
        this.credential = credential;
        this.outcome = outcome;
        this.publication = publication;
        this.landingBranch = landingBranch;
<<<<<<< HEAD
        remote = new GitReviewRemote(repo, credential);
    }

    PublishCycle withRemote(ReviewPush.Remote remote, ReviewPush.Pause pause) {
        this.remote = remote;
        this.pause = pause;
        return this;
=======
        this.merge = new MergeResolution(repo, baseCommit, publication.mergedBaseTip());
>>>>>>> spire-base-9cc382123615478a8ed22d7093a4ddde61ea5a86
    }

    /**
     * Where the head would land: the permit's merged base tip when there is one, else the destination as this
     * process's own clone holds it. A fix without a base tip excuses nothing, yet its agent can still merge the
     * base and revert it without differing from the approved head.
     */
    private String landingTip() throws IOException {
        if (publication.mergedBaseTip() != null || landingBranch == null) {
            return publication.mergedBaseTip();
        }
        return repo.localHead(landingBranch).orElseThrow(() -> new BaseTipUnavailableException(
                "the pull request's base " + landingBranch + " is not in the publisher's clone"));
    }

    /**
     * Whether a held checkpoint extends the head its build started from (M4 slice 3, A2). A rewritten history under a
     * plan step is refused and reported, with no checkpoint, so nothing downstream can verify or deliver it.
     */
    private boolean onTheChain(String sha) {
        String start = publication.startHead();
        try {
            if (start == null || repo.descendsFrom(sha, start)) {
                return true;
            }
        } catch (IOException unreadable) {
            outcome.failed("START_NOT_DESCENDED", "The commit ancestry could not be read");
            return false;
        }
        outcome.failed("START_NOT_DESCENDED", "The checkpoint does not descend from the start");
        return false;
    }

    /**
     * @return whether the run may continue. False means the gate refused, and a gate trip
     *         TERMINATES the run — the next bundle would carry the same refused commit plus more.
     */
    public boolean handle(Path bundle) {
        if (publication.mode() == PublicationPolicy.Mode.PERMITTED && (published || pushFailed)) return published;
        Judged judged = judge(bundle);
        if (!judged.carryOn()) pushFailed = true;
        if (judged.changes() == null) {
            return judged.carryOn();
        }
        if (publication.mode() == PublicationPolicy.Mode.HELD) {
            if (!onTheChain(judged.sha())) {
                return false;
            }
            checkpoint = judged.sha();
            outcome.checkpoint(checkpoint, judged.changes().paths());
            return true;
        }
        return push(judged);
    }

    /**
     * Every bundle of an agent that has ended: each is judged, in order, and only the last readable head is pushed, once.
     * Judging the last alone would not do: the gate compares two trees, so a protected file added in one checkpoint and
     * removed in a later one would be invisible, and its commit would still reach the forge. With no readable bundle
     * that is said, so the worker can tell an ended publisher from one whose log was lost.
     *
     * @return whether nothing was refused and the push, if there was one, succeeded
     */
    boolean handleAll(List<Path> bundles) {
        Judged last = null;
        for (Path bundle : bundles) {
            Judged judged = judge(bundle);
            if (!judged.carryOn()) {
                return false;
            }
            last = judged.changes() == null ? last : judged;
        }
        if (last == null) {
            outcome.nothingToPublish();
            return true;
        }
        return push(last);
    }

    /** The last checkpoint that was reported with work in it, or null. */
    String checkpoint() {
        return checkpoint;
    }

    /** A bundle that was read and gated. With no {@code changes} there is nothing to publish from it. */
    private record Judged(boolean carryOn, String sha, ChangeSet changes) {
        static final Judged SKIP = new Judged(true, null, null);
        static final Judged STOP = new Judged(false, null, null);
    }

    private Judged judge(Path bundle) {
        bundleSeen = true;
        try {
            String sha = repo.fetchBundle(bundle, bundleMaxBytes);
            // A fresh permitted publisher sees every old checkpoint. Only its exact authorized
            // head is relevant, even when an earlier checkpoint would fail today's path gate.
            if (!publication.selects(sha)) {
                return Judged.SKIP;
            }
            ChangeSet changes = repo.changesSince(baseCommit, sha,
                    new PublishRepo.BaseTips(publication.mergedBaseTip(), landingTip()));
            return gated(new Judged(true, sha, changes), merge.marksIn(sha));
        } catch (BaseTipUnavailableException unavailable) {
            // Not an unreadable bundle to skip: the permit's base tip cannot excuse anything, so nothing is pushed.
            outcome.failed("BASE_TIP_UNAVAILABLE", "The base tip is unavailable");
            return Judged.STOP;
        } catch (GitAPIException | IOException | BundleTooLargeException | EmptyBundleException
                 | AmbiguousBundleException | UnsafeTreePathException e) {
            // A bundle that cannot be read is not a refusal and not a push. Reported and skipped:
            // the agent is still working, and the next checkpoint may be fine. Named rather than
            // caught as Exception so that a NEW failure mode surfaces as a crash to be classified,
            // not as one more "unreadable bundle" nobody looks at.
            outcome.failed("BUNDLE_UNREADABLE", "The bundle could not be read");
            return Judged.SKIP;
        }
    }

    /**
     * The gate runs BEFORE the push, always. There is no ordering in which a refusal that arrives after a push means
     * anything. A bundle it allows is still no checkpoint while conflict marks are left ({@link MergeResolution}).
     */
    private Judged gated(Judged read, List<String> marks) {
        PushDecision decision = PushGate.decideCompiled(read.changes(), profile);
        if (!decision.allowed()) {
            outcome.refused(decision.blocked(), read.changes().paths());
            return Judged.STOP;
        }
        return merge.settled(marks) ? read : Judged.SKIP;
    }

    private boolean push(Judged judged) {
        // Check after reading/diffing/gating, immediately before the network write. A permit
        // that expired during an expensive bundle read is no longer authority to publish it.
        pushFailed = true;
        if (publication.reviewFix()) {
            published = new ReviewPush(publication, branch, remote, pause, outcome).deliver(judged.changes());
            pushFailed = !published;
            return published;
        }
        if (!publication.validNow()) {
            outcome.failed("PUBLICATION_PERMIT_EXPIRED", "The publication permit is not currently valid");
            return false;
        }

        try {
            if (remoteHeadMoved()) {
                return false;
            }
            if (!publication.validNow()) {
                outcome.failed("PUBLICATION_PERMIT_EXPIRED", "The publication permit is not currently valid");
                return false;
            }
            outcome.pushed(repo.pushRef(new PublishRepo.LeasedUpdate(judged.sha(), branch, publication.expectedRemoteHead()), credential), judged.changes().paths());
            pushFailed = false;
            published = true;
            return true;
        } catch (PushRefusedException refusal) {
            outcome.failed(refusal.isNonFastForward() ? "NON_FAST_FORWARD" : "PUSH_REJECTED",
                    refusal.category().name());
        } catch (GitAPIException transport) {
            outcome.failed("PUSH_TRANSPORT_FAILED", "The forge connection failed");
        }
        return false;
    }

    /**
     * A land fix (M4 slice 7a) pushes only while the item branch still points at the approved head. Read
     * immediately before the push, so a person's push after approval is refused by name rather than overwritten
     * or reported as a generic divergence; the non-force push remains the second guard.
     */
    private boolean remoteHeadMoved() throws GitAPIException {
        String expected = publication.expectedRemoteHead();
        if (expected == null) {
            return false;
        }
        Optional<String> remote = repo.remoteHead(branch, credential);
        if (remote.filter(expected::equals).isPresent()) {
            return false;
        }
        outcome.failed("REMOTE_HEAD_MOVED", "The destination changed or disappeared");
        return true;
    }

    /**
     * A held plan step started from the base whose agent wrote no bundle at all committed nothing (M4 slice 3, §6.7): it is
     * reported as an empty checkpoint at the base, but only when the run worker allowed it (decision 14). A run started
     * from a checkpoint always bundles its start (amendment 3), so one without a bundle holds nothing and keeps today's
     * missing checkpoint: reported empty, it would replace the run that holds the chain. Called after DONE and the last
     * drain, so no bundle can follow.
     */
    void reportEmpty() {
        if (publication.mode() == PublicationPolicy.Mode.HELD && publication.emptyAllowed() && publication.startHead() == null
                && !bundleSeen) {
            outcome.emptyCheckpoint(baseCommit);
        }
    }

    /**
     * The last word, once no bundle can follow. A merge whose last state still holds conflict marks fails, and permitted
     * publication that pushed nothing is visible as missing work.
     */
    boolean finish() {
<<<<<<< HEAD
        if (pushFailed) return false;
=======
        if (!merge.finish(outcome)) {
            return false;
        }
>>>>>>> spire-base-9cc382123615478a8ed22d7093a4ddde61ea5a86
        if (publication.mode() == PublicationPolicy.Mode.PERMITTED && !published) {
            outcome.failed("PERMITTED_HEAD_UNAVAILABLE", "The retained handoff has no publishable permitted head");
            return false;
        }
        return true;
    }
}
