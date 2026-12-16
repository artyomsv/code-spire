package dev.codespire.worker.pipeline;

import dev.codespire.contract.llm.RoundPrompts;
import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.FilePatch;
import dev.codespire.contract.scm.Hunk;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.diff.UnifiedDiffParser;
import org.jboss.logging.Logger;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * The change since the last reviewed head through a force push or a rebase
 * (docs/superpowers/specs/2026-12-16-force-push-delta-design.md): the pull request's own diff as it was reviewed, from
 * the target branch head stored for the prior head ({@link ReviewBase#KEY}), against its diff now. The forge's compare
 * from the prior head cannot be used: after a rebase it holds every change merged in from the target branch. Never
 * throws; every fault is the {@link InterHeadDiff.Unreachable} it was given, which bounds nothing. Nothing new is
 * stored (ADR-011).
 */
final class ForcePushDelta {

    private static final Logger LOG = Logger.getLogger(ForcePushDelta.class);

    private final CommentIdempotencyStore idempotency;
    private final DiffSource source;
    private final String reviewId;
    private final RepoRef repo;

    /** For the review and repository of {@code target}; its target branch is not read. */
    ForcePushDelta(CommentIdempotencyStore idempotency, DiffSource source, ReviewBase.Target target) {
        this.idempotency = idempotency;
        this.source = source;
        this.reviewId = target.reviewId();
        this.repo = target.repo();
    }

    /**
     * {@code diff}, or for a rewritten history the delta recovered from the pull request's diff then and {@code now}
     * (this head's files; null when unknown). Anything but a rewritten {@link InterHeadDiff.Unreachable} is returned
     * as it is.
     */
    InterHeadDiff recover(InterHeadDiff diff, List<FilePatch> now) {
        if (!(diff instanceof InterHeadDiff.Unreachable given) || !given.rewritten() || now == null || now.isEmpty()
                || !DeltaLines.complete(now)) {
            return diff;
        }
        try {
            String then = idempotency.postedFor(reviewId, given.priorHead()).get(ReviewBase.KEY);
            if (!RoundPrompts.isCommitId(then)) {
                return given; // nothing stored: a branch name is no safe base (design, call 5)
            }
            List<FilePatch> before = parsed(source.fetchCompareDiff(repo, then, given.priorHead()));
            if (before.isEmpty() || !DeltaLines.complete(before)) {
                LOG.infof("The pull request at %s could not be read whole: the force push is not bounded",
                        given.priorHead());
                return given;
            }
            return interdiff(given.priorHead(), before, now);
        } catch (RuntimeException e) { // the class only: a forge's error body may quote a credential
            LOG.infof("The pull request at %s is unavailable (%s): the force push is not bounded", given.priorHead(),
                    e.getClass().getSimpleName());
            return given;
        }
    }

    /** As {@link #recover(InterHeadDiff, List)}, with the pull request diff when it is of {@code head} and not cut. */
    InterHeadDiff recover(InterHeadDiff diff, Diff pullRequest, String head) {
        boolean usable = pullRequest != null && !pullRequest.truncated() && Commits.matches(pullRequest.headCommit(), head);
        return recover(diff, usable ? pullRequest.files() : null);
    }

    private static List<FilePatch> parsed(String text) {
        return text == null || text.isBlank() ? List.of() : UnifiedDiffParser.parse(text);
    }

    /**
     * The interdiff of two pull request diffs (design §2, steps 3 to 5). No patches when a file of {@code before} is not
     * in {@code now}: it left the pull request, or the force push renamed it, and the model then reads the whole change.
     */
    static InterHeadDiff.Changed interdiff(String priorHead, List<FilePatch> before, List<FilePatch> now) {
        Map<String, FilePatch> earlier = new HashMap<>();
        for (FilePatch patch : before) {
            earlier.put(key(patch), patch);
        }
        Set<String> seen = new HashSet<>();
        Map<String, Set<Integer>> lines = new HashMap<>();
        List<FilePatch> patches = new ArrayList<>();
        for (FilePatch patch : now) {
            FilePatch then = earlier.get(key(patch));
            if (then != null) {
                seen.add(key(then));
            }
            if (patch.newPath() == null && then == null) {
                patches.add(patch); // a deletion the force push made: sent whole
            }
            if (patch.newPath() == null) {
                continue;
            }
            Set<Integer> changed = InterdiffLines.of(then, patch);
            if (changed.isEmpty()) {
                continue;
            }
            lines.put(patch.newPath(), changed);
            patches.add(changed == DeltaLines.WHOLE_FILE ? patch : withHunksTouching(patch, changed));
        }
        boolean departed = before.stream().anyMatch(patch -> !seen.contains(key(patch)));
        return new InterHeadDiff.Changed(priorHead, lines, departed ? List.of() : patches, true, true);
    }

    /** A file by its new path; a deleted file, which has none, by its old one. */
    private static String key(FilePatch patch) {
        return patch.newPath() != null ? "+" + patch.newPath() : "-" + Objects.toString(patch.oldPath(), "");
    }

    private static FilePatch withHunksTouching(FilePatch patch, Set<Integer> changed) {
        List<Hunk> hunks = patch.hunks().stream().filter(hunk -> InterdiffLines.touches(hunk, changed)).toList();
        return new FilePatch(patch.oldPath(), patch.newPath(), patch.change(), patch.language(), patch.binary(),
                patch.tooLarge(), hunks);
    }
}
