package dev.codespire.orchestrator.readmodel;

import dev.codespire.contract.review.DecidedFinding;
import dev.codespire.contract.review.Decline;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.PriorFinding;
import org.jboss.logging.Logger;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The declined findings a prior run carries to the next review: the ACKNOWLEDGED entries of {@code reconciliation_json}
 * with their note (the person's reason). A fixed or removed finding is not listed, so a later return of the same
 * problem is still reported. Bounded, so a long-lived pull request's command still fits the bus.
 */
final class DeclinedFindings {

    private static final Logger LOG = Logger.getLogger(DeclinedFindings.class);

    /** The newest declines kept (spec §5: up to 50); the prompt and the harness file cut further. */
    static final int MAX_FINDINGS = 50;

    /** The longest message or note kept, in characters. */
    static final int MAX_TEXT = 400;

    private DeclinedFindings() {
    }

    /**
     * The newest {@link #MAX_FINDINGS} declines, oldest first. One the open set holds again, by its thread or its place,
     * is left out: it is judged with the open findings. A malformed entry is skipped, never thrown.
     */
    static List<DecidedFinding> of(List<ReviewProjection.ReconciliationEntry> entries, List<PriorFinding> open,
                                   String reviewId) {
        Set<String> openKeys = openKeys(open);
        List<DecidedFinding> newestFirst = new ArrayList<>();
        for (int i = entries.size() - 1; i >= 0 && newestFirst.size() < MAX_FINDINGS; i--) {
            ReviewProjection.ReconciliationEntry entry = entries.get(i);
            if (entry == null || !FindingVerdict.Status.ACKNOWLEDGED.name().equals(entry.status())
                    || openKeys.contains(ReviewProjection.reconciliationKey(entry))
                    // A recorded decline is its thread's (slice 3): another finding on the same line does not undo it.
                    || (!entry.declined() && openKeys.contains("l:" + entry.loc()))) {
                continue;
            }
            try {
                newestFirst.add(declined(entry));
            } catch (RuntimeException e) {
                LOG.warnf("Skipping a malformed declined finding of %s (%s)", reviewId, e.getClass().getSimpleName());
            }
        }
        Collections.reverse(newestFirst);
        return newestFirst;
    }

    private static Set<String> openKeys(List<PriorFinding> open) {
        Set<String> keys = new HashSet<>();
        for (PriorFinding finding : open) {
            if (finding.threadRef() != null) {
                keys.add("t:" + finding.threadRef());
            }
            keys.add("l:" + finding.path() + ":" + finding.line());
        }
        return keys;
    }

    private static DecidedFinding declined(ReviewProjection.ReconciliationEntry entry) {
        int splitAt = entry.loc().lastIndexOf(':');
        return new DecidedFinding(entry.threadRef(), entry.loc().substring(0, splitAt),
                Integer.parseInt(entry.loc().substring(splitAt + 1)), ReviewProjection.severityFromSlug(entry.sev()),
                cut(entry.msg()), FindingVerdict.Status.ACKNOWLEDGED, cut(entry.note()), declineOf(entry));
    }

    /** How and who, for an entry a person declined (slice 3); null for an older acknowledged one. */
    private static Decline declineOf(ReviewProjection.ReconciliationEntry entry) {
        return entry.src() == null ? null
                : new Decline(Decline.Source.valueOf(entry.src()), entry.byId(), entry.by());
    }

    private static String cut(String text) {
        return text == null || text.length() <= MAX_TEXT ? text : text.substring(0, MAX_TEXT) + "…";
    }
}
