package dev.codespire.workspace;

import org.eclipse.jgit.errors.IncorrectObjectTypeException;
import org.eclipse.jgit.errors.MissingObjectException;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.revwalk.filter.RevFilter;
import org.eclipse.jgit.treewalk.TreeWalk;

import java.io.IOException;

/** Reads of a pull request's base in the publisher's clone, for the judgement of what a push changes. */
final class BaseCommits {

    private final Repository repo;

    BaseCommits(Repository repo) {
        this.repo = repo;
    }

    /** @throws BaseTipUnavailableException when the clone does not hold the commit */
    static RevCommit tip(RevWalk walk, String baseTip) throws IOException {
        try {
            return walk.parseCommit(ObjectId.fromString(baseTip));
        } catch (MissingObjectException | IncorrectObjectTypeException | IllegalArgumentException missing) {
            throw new BaseTipUnavailableException("the merged base tip " + baseTip
                    + " is not in this repository: " + missing.getMessage());
        }
    }

    /**
     * A head to land on a base, and the approved head it was built from.
     *
     * @param headFrom     the commit landing {@code head} merges from
     * @param approvedFrom the commit landing {@code approved} would have merged from
     */
    record Landing(RevCommit head, RevCommit approved, RevCommit target, RevCommit headFrom, RevCommit approvedFrom) {
    }

    Landing landing(String approved, String sha, String landingTip) throws IOException {
        try (RevWalk walk = new RevWalk(repo)) {
            RevCommit head = walk.parseCommit(ObjectId.fromString(sha));
            RevCommit approvedHead = walk.parseCommit(ObjectId.fromString(approved));
            RevCommit target = tip(walk, landingTip);
            return new Landing(head, approvedHead, target, mergeBase(head, target), mergeBase(approvedHead, target));
        }
    }

    /**
     * Whether landing changes {@code path} only as the approved head already did. That approval was for the base of then:
     * once the head holds the base, a path the base changed too is a conflict settled for the approved side, and what the
     * base did to it is lost. That is not what was approved, so a protected path needs a person.
     */
    boolean approvedChange(Landing landing, String path) throws IOException {
        if (!sameEntry(path, landing.head(), landing.approved())
                || sameEntry(path, landing.approved(), landing.approvedFrom())) {
            return false;
        }
        boolean baseMerged = landing.headFrom().equals(landing.target());
        return !baseMerged || sameEntry(path, landing.target(), landing.approvedFrom());
    }

    /** The commit landing {@code head} on {@code target} merges from; none means nothing can be judged. */
    RevCommit mergeBase(RevCommit head, RevCommit target) throws IOException {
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

    /** Whether {@code path} has the same blob and mode in both commits, or is absent from both. */
    boolean sameEntry(String path, RevCommit one, RevCommit other) throws IOException {
        try (TreeWalk atOne = TreeWalk.forPath(repo, path, one.getTree());
             TreeWalk atOther = TreeWalk.forPath(repo, path, other.getTree())) {
            if (atOne == null || atOther == null) {
                return atOne == null && atOther == null;
            }
            return atOne.getObjectId(0).equals(atOther.getObjectId(0))
                    && atOne.getFileMode(0).equals(atOther.getFileMode(0));
        }
    }
}
