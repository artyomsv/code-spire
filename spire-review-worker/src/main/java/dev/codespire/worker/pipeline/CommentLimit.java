package dev.codespire.worker.pipeline;

import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.Severity;
import dev.codespire.worker.pipeline.NativeReviewPost.Anchored;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * How many comments are sent with one review (artyomsv/code-spire#721). A forge refuses a review that creates too much at
 * once, on every try: GitHub refused 101 comments ten times in 45 minutes and took 69. The rest follow one by one.
 */
final class CommentLimit {

    /** Below what GitHub documents, about 80 new contents in a minute, because the round's replies count as well. */
    static final int COMMENTS = 50;

    private CommentLimit() {
    }

    /**
     * The anchors whose comments follow one by one; the most severe go with the review. Asked with all anchors of the run,
     * so that a redelivery makes the same choice.
     */
    static Set<String> rest(Map<String, Anchored> anchored) {
        return anchored.entrySet().stream()
                .sorted(Comparator.comparing(entry -> worst(entry.getValue().findings()))) // stable: equal ones keep their order
                .skip(COMMENTS)
                .map(Map.Entry::getKey)
                .collect(Collectors.toUnmodifiableSet());
    }

    private static Severity worst(List<Finding> findings) {
        return findings.stream().map(Finding::severity).min(Comparator.naturalOrder()).orElse(Severity.NIT);
    }
}
