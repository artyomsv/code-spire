package dev.codespire.worker.pipeline;

import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.FindingCategory;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.Severity;
import org.jboss.logging.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The rule severity cap (review quality increment 4b, design §2), enforced in code rather than only asked for in the
 * prompt. A finding with category RULES, or one that cites a rule file, is at most MINOR; at most MAJOR when the file
 * it cites was delivered to this review and is {@code blocking}. A rule alone never makes a finding BLOCKER.
 *
 * <p>Both review paths call it right after parsing, before the re-review scope bound (which keeps MAJOR and above
 * anywhere, so a BLOCKER rule finding must be lowered first) and before the result is stored, so the posted comment,
 * the verdict and a redelivery all see the capped severity. The cited file is model text: it counts as blocking only
 * when it names a delivered blocking file exactly; anything else is non-blocking.
 *
 * <p>Limit, stated on purpose: a finding that cites no rule file and is not in the RULES category escapes the cap. It
 * is a correctness or security claim. The log line counts RULES findings that cite no file, to measure how often the
 * model leaves the field out.
 */
final class RuleSeverityCap {

    private static final Logger LOG = Logger.getLogger(RuleSeverityCap.class);

    private RuleSeverityCap() {
    }

    /** The result with every rule finding at or below its cap; the result itself when nothing was lowered. */
    static ReviewResult apply(ReviewResult result, Set<String> blockingRules) {
        if (result.findings() == null || result.findings().isEmpty()) {
            return result;
        }
        List<Finding> capped = new ArrayList<>();
        int lowered = 0;
        for (Finding finding : result.findings()) {
            Severity cap = capFor(finding, blockingRules);
            boolean above = cap != null && finding.severity() != null && finding.severity().ordinal() < cap.ordinal();
            capped.add(above ? finding.withSeverity(cap) : finding);
            lowered += above ? 1 : 0;
        }
        long unnamed = result.findings().stream()
                .filter(f -> f.category() == FindingCategory.RULES && f.rule() == null).count();
        LOG.debugf("Rule severity cap: %d of %d findings lowered; %d RULES findings cite no rule file",
                lowered, result.findings().size(), unnamed);
        return lowered == 0 ? result : result.withFindings(capped);
    }

    /** The highest severity a finding may keep, or null when it is not a rule finding. */
    static Severity capFor(Finding finding, Set<String> blockingRules) {
        boolean citesRule = finding.rule() != null;
        if (!citesRule && finding.category() != FindingCategory.RULES) {
            return null;
        }
        return citesRule && blockingRules.contains(finding.rule().strip()) ? Severity.MAJOR : Severity.MINOR;
    }
}
