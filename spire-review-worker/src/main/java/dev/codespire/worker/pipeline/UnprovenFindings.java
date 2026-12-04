package dev.codespire.worker.pipeline;

import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.Severity;

import java.util.List;

/**
 * Leaves out a finding the model could not back with a failure scenario (review quality increment 7a). The locked
 * contract asks every finding for the concrete failing input or state and the wrong result it causes; a MINOR or
 * higher finding without one is not a finding, so it is dropped and counted, and the posted summary says how many.
 * INFO and NIT need none. Runs on both paths right after the rule cap, before anything is posted or stored.
 */
final class UnprovenFindings {

    private UnprovenFindings() {
    }

    /** The result without its unproven findings, counting them; unchanged when every finding has a scenario. */
    static ReviewResult dropped(ReviewResult result) {
        if (result.findings() == null || result.findings().isEmpty()) {
            return result;
        }
        List<Finding> kept = result.findings().stream().filter(UnprovenFindings::proven).toList();
        int dropped = result.findings().size() - kept.size();
        return dropped == 0 ? result : result.withUnprovenDropped(kept, result.unprovenDropped() + dropped);
    }

    private static boolean proven(Finding finding) {
        return finding.severity() == Severity.INFO || finding.severity() == Severity.NIT
                || (finding.scenario() != null && !finding.scenario().isBlank());
    }
}
