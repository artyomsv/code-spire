package dev.codespire.worker.pipeline;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.review.DecidedFinding;
import dev.codespire.contract.review.DroppedMatch;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.scm.FilePatch;
import org.jboss.logging.Logger;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * A new finding that matches a declined one is not posted (round-aware re-review, slice 3, spec §5): the prompt lists
 * the declined findings, and this filter is the deterministic half, since a prompt list alone leaks. Same file (a
 * rename since the last head is followed) and either near the declined line with some words shared, or most words
 * shared. A BLOCKER is never dropped, and every dropped finding is named in the posted body.
 *
 * <p>The declined line is where the finding was when it was declined, not where the forge shows its thread now: after
 * pushes it can be stale, so a place match also needs {@link #PLACE_SHARE} of the words (a correction to the spec,
 * which matches by place alone on the forge's current line).
 *
 * <p>Tuned on 18 collected pull requests (spec §9, 2026-12-11): of 479 later threads with an earlier closed thread in
 * the same file, the best word share (common words removed) was 0.5 or more for 7 and 0.7 or more for 1; a hand check
 * of the 20 closest pairs found 1 repeat and 19 different findings in the same area. So text alone must be nearly the
 * same, and common words are not counted: they made unrelated findings share 30 % and more.
 */
final class DeclinedMatch {

    /** How many lines from the declined line a new finding's range may be. */
    static final int PLACE_LINES = 3;

    /** The word share a match by place also needs. */
    static final double PLACE_SHARE = 0.5;

    /** The word share that matches anywhere in the file. */
    static final double TEXT_SHARE = 0.7;

    /** Words every finding uses; counted, they made unrelated findings look alike. */
    private static final Set<String> COMMON = Set.of("a", "an", "the", "of", "to", "in", "on", "at", "for", "and",
            "or", "is", "are", "be", "it", "this", "that", "with", "as", "by", "from", "not", "no", "when", "if", "its",
            "into", "was", "can", "will", "so", "but", "than", "then", "which", "only", "after", "before", "does",
            "do", "has", "have");

    private static final Logger LOG = Logger.getLogger(DeclinedMatch.class);

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private DeclinedMatch() {
    }

    /**
     * {@code result} without the new findings that match an entry of {@code decided} that has a decline, each named in
     * {@link ReviewResult#declinedMatched()}. {@code diff} gives the renames since the last head.
     */
    static ReviewResult drop(ReviewResult result, List<DecidedFinding> decided, InterHeadDiff diff) {
        List<DecidedFinding> declined = decided == null ? List.of()
                : decided.stream().filter(d -> d.decline() != null).toList();
        if (result.findings() == null || result.findings().isEmpty() || declined.isEmpty()) {
            return result;
        }
        Map<String, String> renames = renames(diff);
        List<Finding> kept = new ArrayList<>();
        List<DroppedMatch> dropped = new ArrayList<>(result.declinedMatched());
        for (Finding finding : result.findings()) {
            if (finding.severity() != Severity.BLOCKER
                    && declined.stream().anyMatch(d -> matches(finding, d, renames))) {
                dropped.add(new DroppedMatch(finding.path(), finding.range().startLine(), finding.severity(),
                        finding.message()));
            } else {
                kept.add(finding);
            }
        }
        return dropped.size() == result.declinedMatched().size() ? result
                : result.withFindings(kept).withDeclinedMatched(dropped);
    }

    static boolean matches(Finding finding, DecidedFinding declined, Map<String, String> renames) {
        String declinedPath = renames.getOrDefault(declined.path(), declined.path());
        if (!declinedPath.equals(finding.path())) {
            return false;
        }
        double share = share(finding.message(), declined.message());
        return share >= TEXT_SHARE || (share >= PLACE_SHARE && distance(finding, declined.line()) <= PLACE_LINES);
    }

    private static int distance(Finding finding, int line) {
        int start = finding.range().startLine();
        int end = Math.max(start, finding.range().endLine());
        return line >= start && line <= end ? 0 : Math.min(Math.abs(start - line), Math.abs(end - line));
    }

    /** The share of words two messages have in common: |A∩B| / max(|A|, |B|); 0 when either has none. */
    static double share(String a, String b) {
        Set<String> left = words(a);
        Set<String> right = words(b);
        if (left.isEmpty() || right.isEmpty()) {
            return 0;
        }
        Set<String> common = new HashSet<>(left);
        common.retainAll(right);
        return (double) common.size() / Math.max(left.size(), right.size());
    }

    /** Lower case, code spans removed, punctuation as spaces, common words left out. */
    static Set<String> words(String message) {
        if (message == null) {
            return Set.of();
        }
        String plain = message.toLowerCase(Locale.ROOT).replaceAll("`[^`]*`", " ").replaceAll("[^\\p{L}\\p{N}]+", " ");
        Set<String> words = new HashSet<>();
        for (String word : plain.trim().split(" ")) {
            if (!word.isEmpty() && !COMMON.contains(word)) {
                words.add(word);
            }
        }
        return words;
    }

    private static Map<String, String> renames(InterHeadDiff diff) {
        Map<String, String> renames = new HashMap<>();
        if (diff instanceof InterHeadDiff.Changed changed) {
            for (FilePatch patch : changed.patches()) {
                if (patch.oldPath() != null && patch.newPath() != null && !patch.oldPath().equals(patch.newPath())) {
                    renames.put(patch.oldPath(), patch.newPath());
                }
            }
        }
        return renames;
    }

    /** The declined list as a harness prepare keeps it for the finish, which has no prior run. */
    static String write(List<DecidedFinding> decided) {
        try {
            return MAPPER.writeValueAsString(decided);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("the declined findings could not be written", e);
        }
    }

    /** The declined list a prepare kept; empty when it kept none or it cannot be read. */
    static List<DecidedFinding> read(String stored) {
        if (stored == null || stored.isBlank()) {
            return List.of();
        }
        try {
            return MAPPER.readValue(stored, new TypeReference<List<DecidedFinding>>() { });
        } catch (JsonProcessingException e) {
            // Best effort: the finish still posts; only the match against declined findings is skipped.
            LOG.warnf(e, "Declined findings kept by the prepare not read: new findings are not matched against them");
            return List.of();
        }
    }
}
