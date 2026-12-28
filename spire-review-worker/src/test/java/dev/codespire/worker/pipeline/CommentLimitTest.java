package dev.codespire.worker.pipeline;

import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.Severity;
import dev.codespire.worker.pipeline.NativeReviewPost.Anchored;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Which comments of a large review go with it (artyomsv/code-spire#721). */
class CommentLimitTest {

    private final Map<String, Anchored> anchored = new LinkedHashMap<>();

    @Test
    void aReviewAtTheLimitTakesEveryComment() {
        for (int i = 0; i < CommentLimit.COMMENTS; i++) {
            anchor("TEST-" + i, Severity.NIT);
        }
        assertEquals(Set.of(), CommentLimit.rest(anchored));
    }

    @Test
    void theLeastSevereFollowAndASharedAnchorCountsAsItsWorstFinding() {
        anchor("TEST-nit", Severity.NIT);
        anchor("TEST-shared", Severity.NIT, Severity.BLOCKER);
        for (int i = 0; i < CommentLimit.COMMENTS; i++) {
            anchor("TEST-" + i, Severity.MINOR);
        }
        assertEquals(Set.of("TEST-" + (CommentLimit.COMMENTS - 1), "TEST-nit"), CommentLimit.rest(anchored));
    }

    private void anchor(String key, Severity... severities) {
        anchored.put(key, new Anchored(null, Arrays.stream(severities)
                .map(severity -> new Finding("src/TEST.java", new LineRange(1, 1), severity, key, null)).toList()));
    }
}
