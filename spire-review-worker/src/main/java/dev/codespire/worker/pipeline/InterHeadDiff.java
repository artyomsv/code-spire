package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.GenerateReview;
import dev.codespire.contract.port.DiffSource;
import dev.codespire.diff.UnifiedDiffParser;
import org.jboss.logging.Logger;

import dev.codespire.contract.scm.DiffLine;
import dev.codespire.contract.scm.FilePatch;
import dev.codespire.contract.scm.Hunk;
import dev.codespire.contract.scm.LineType;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * What changed between the last reviewed head and this one, for the re-review scope bound (review quality increment
 * 3, design §3). It is fetched on its own, apart from reconcile: a review with no open prior findings never
 * reconciles, and that is the round that widens. Unlike {@link ReconcileSteps#compareOrNull}, it tells a blank
 * compare (nothing changed) from a failed one (the prior head is gone), because the bound treats them oppositely.
 */
sealed interface InterHeadDiff {

    Logger LOG = Logger.getLogger(InterHeadDiff.class);

    /** No earlier reviewed head: a first review, never bounded. */
    record NotBounded() implements InterHeadDiff {
    }

    /** The head was reviewed before (a Re-run): nothing changed, so only MAJOR and above may be new. */
    record SameHead(String priorHead) implements InterHeadDiff {
    }

    /** The prior head could not be compared (a force push, a rebase, a provider fault): the bound fails open. */
    record Unreachable(String priorHead) implements InterHeadDiff {
    }

    /**
     * The new-side lines changed since the prior head, per new path; {@link DeltaLines#WHOLE_FILE} = all.
     * {@code patches} are the file patches the model may read from round 2 (round-aware re-review, slice 2): the
     * compare's as fetched, and once {@code cut}, the pull request's own hunks that changed since the prior head. Only a
     * cut delta is ever sent, so a change merged in from the target branch never reaches the model.
     */
    record Changed(String priorHead, Map<String, Set<Integer>> newLines, List<FilePatch> patches, boolean cut)
            implements InterHeadDiff {

        public Changed {
            patches = patches == null ? List.of() : List.copyOf(patches);
        }

        /** The changed lines alone, with no patches to send. */
        public Changed(String priorHead, Map<String, Set<Integer>> newLines) {
            this(priorHead, newLines, List.of(), false);
        }

        /**
         * The same prior head, with only the lines the pull request's own diff also changes. Its patches are taken from
         * the pull request's diff, never the compare's (review of PR #535): each file's hunks that hold a delta line,
         * so a target-branch change beside the pull request's own in one file is never sent, and each file the pull
         * request deletes that the compare deleted too, so the model still sees why a caller changed. With no compare
         * patches (an ancestry the forge did not confirm) there is nothing to send.
         */
        Changed within(List<FilePatch> pullRequest) {
            Map<String, Set<Integer>> lines = DeltaLines.intersect(newLines, DeltaLines.pullRequestLines(pullRequest));
            if (patches.isEmpty()) {
                return new Changed(priorHead, lines, List.of(), true);
            }
            Set<String> deletedSince = new java.util.HashSet<>();
            patches.stream().filter(p -> p.newPath() == null && p.oldPath() != null)
                    .forEach(p -> deletedSince.add(p.oldPath()));
            List<FilePatch> own = new ArrayList<>();
            for (FilePatch patch : pullRequest) {
                if (patch.newPath() == null) {
                    if (deletedSince.contains(patch.oldPath())) {
                        own.add(patch);
                    }
                    continue;
                }
                Set<Integer> changed = lines.getOrDefault(patch.newPath(), Set.of());
                if (changed.isEmpty()) {
                    continue; // only the target branch changed this file since the prior head
                }
                if (changed == DeltaLines.WHOLE_FILE || patch.hunks() == null) {
                    own.add(patch);
                    continue;
                }
                List<Hunk> hunks = patch.hunks().stream().filter(h -> touches(h, changed)).toList();
                if (!hunks.isEmpty()) {
                    own.add(new FilePatch(patch.oldPath(), patch.newPath(), patch.change(), patch.language(),
                            patch.binary(), patch.tooLarge(), hunks));
                }
            }
            return new Changed(priorHead, lines, own, true);
        }

        /**
         * True when a pull request hunk holds a delta line. Its changed lines, removal markers included, are lines of
         * the hunk itself, and pull request hunks never overlap, so any new-side line of it in {@code changed} is one.
         */
        private static boolean touches(Hunk hunk, Set<Integer> changed) {
            if (hunk.lines() == null) {
                return false;
            }
            for (DiffLine line : hunk.lines()) {
                if (line.type() != LineType.REMOVED && line.newLine() != null && changed.contains(line.newLine())) {
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * {@code diff} limited to the pull request's own changed lines (round-aware re-review, spec §2), so lines merged in
     * from the target branch are never part of the delta. Every other variant, and an unknown pull request diff, is
     * returned unchanged: the bound fails open. A diff is unknown when it is {@code null} (it could not be read whole),
     * has no file (a pull request that changes nothing has no delta to keep, and a forge's error page parses to none),
     * or has a hunk that ends early.
     */
    static InterHeadDiff withinPullRequest(InterHeadDiff diff, dev.codespire.contract.scm.Diff pullRequest, String head) {
        boolean usable = pullRequest != null && !pullRequest.truncated() && Commits.matches(pullRequest.headCommit(), head);
        return withinPullRequest(diff, usable ? pullRequest.files() : null);
    }

    /** The API path's delta: {@link #forReview} within the pull request's own diff, when that diff is of this head. */
    static InterHeadDiff forReviewWithin(DiffSource source, GenerateReview command, dev.codespire.contract.scm.Diff diff) {
        return withinPullRequest(forReview(source, command), diff, command.commit());
    }

    static InterHeadDiff withinPullRequest(InterHeadDiff diff, List<FilePatch> pullRequestFiles) {
        if (diff instanceof Changed changed && pullRequestFiles != null && !pullRequestFiles.isEmpty()
                && DeltaLines.complete(pullRequestFiles)) {
            return changed.within(pullRequestFiles);
        }
        return diff;
    }

    /** The API path's inter-head diff: from the prior run's head (null on a first review) to the command's head. */
    static InterHeadDiff forReview(DiffSource source, GenerateReview command) {
        return fetch(source, new ReconcileSteps.ReviewAt(command.repo(), command.prId(), command.commit()),
                command.priorRun() == null ? null : command.priorRun().headCommit());
    }

    /** Never throws: every failure to compare is {@link Unreachable}. */
    static InterHeadDiff fetch(DiffSource source, ReconcileSteps.ReviewAt at, String priorHead) {
        if (priorHead == null || priorHead.isBlank()) {
            return new NotBounded();
        }
        if (Commits.matches(priorHead, at.commit())) {
            return new SameHead(priorHead);
        }
        Optional<Boolean> ancestry = ancestry(source, at, priorHead);
        if (ancestry.equals(Optional.of(false))) {
            return new Unreachable(priorHead);
        }
        String compare;
        try {
            compare = source.fetchCompareDiff(at.repo(), priorHead, at.commit());
        } catch (RuntimeException e) {
            // The class only: a forge error message can quote its response body (review of PR #535).
            LOG.infof("compare %s..%s unavailable for the scope bound (%s): not bounding", priorHead, at.commit(),
                    e.getClass().getSimpleName());
            return new Unreachable(priorHead);
        }
        if (compare == null) {
            return new Unreachable(priorHead);
        }
        if (compare.isBlank()) {
            return new SameHead(priorHead);
        }
        List<FilePatch> patches = UnifiedDiffParser.parse(compare);
        if (patches.isEmpty()) { // text that is not a diff (a proxy's page): the delta is unknown, so nothing is dropped
            LOG.infof("compare %s..%s returned no file patches: not bounding", priorHead, at.commit());
            return new Unreachable(priorHead);
        }
        if (!DeltaLines.complete(patches)) { // cut inside a hunk: a missing line would read as unchanged
            LOG.infof("compare %s..%s has a hunk shorter than its header: not bounding", priorHead, at.commit());
            return new Unreachable(priorHead);
        }
        // Only a confirmed ancestor's compare is a delta the model may read (slice 2); an unknown one still bounds.
        return new Changed(priorHead, DeltaLines.changedNewLines(patches),
                ancestry.orElse(false) ? patches : List.of(), false);
    }

    /**
     * What the forge says of the prior head: false is a force push or a rebase (a compare would read as a delta and is
     * not one). A forge that cannot say (Bitbucket), or a failed read, is empty: the compare still bounds the findings,
     * but the model never reads it as the delta.
     */
    private static Optional<Boolean> ancestry(DiffSource source, ReconcileSteps.ReviewAt at, String priorHead) {
        try {
            return source.isAncestor(at.repo(), priorHead, at.commit());
        } catch (RuntimeException e) {
            LOG.infof("ancestry of %s in %s unavailable (%s): comparing anyway", priorHead, at.commit(),
                    e.getClass().getSimpleName());
            return Optional.empty();
        }
    }
}
