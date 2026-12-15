package dev.codespire.orchestrator.memory;

import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.scm.RepoRef;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.util.ArrayList;
import java.util.List;

/**
 * Hides the findings an operator has approved hiding — visibly (P4 / FR-10, ADR-027).
 *
 * <p>Runs in the orchestrator between {@code ReviewGenerated} and {@code PostComments}, which is the
 * only site where the findings and the preferences are both in hand: {@code learned_preference}
 * lives in this service's schema, and {@code suppressed_by} can be written in the same pass. Doing it
 * in the worker would mean command-carrying approved preferences per review the way credentials and
 * prompts are (ADR-015) — a strictly larger change for no benefit.
 *
 * <p><b>The model still reviews exactly as it did.</b> This does not touch the prompt, and that is
 * the decision rather than an implementation detail: prompt injection might produce better findings
 * rather than merely fewer, but nothing can tell whether the model honoured the instruction, and a
 * finding it silently skipped leaves no trace anywhere. This project has twice paid for a mechanism
 * that looked installed and was not — the circuit breaker recording a failed future as a success, and
 * ADR-023's {@code 0} that meant <em>unknown</em>. A filter that reports what it removed cannot fail
 * that way.
 */
@ApplicationScoped
public class PreferenceFilter {

    private static final Logger LOG = Logger.getLogger(PreferenceFilter.class);

    /**
     * What survived, and what was hidden by which preference.
     *
     * <p>{@code suppressed} is returned rather than discarded because the rows have to be written
     * with the preference that hid them: a preference that starts hiding findings the team would have
     * acted on is detectable only if the evidence is still there to count.
     *
     * <p>{@code listedHidden} counts the findings hidden from {@link ReviewResult#listed()}, the new findings a
     * re-review bound did not post (artyomsv/code-spire#529). They are counted and never written as suppressions:
     * a suppression names a recorded finding, and a listed one is never recorded.
     */
    public record Filtered(ReviewResult result, List<Suppression> suppressed, int listedHidden) {

        /** Nothing hidden from the listed findings — every caller before artyomsv/code-spire#529. */
        public Filtered(ReviewResult result, List<Suppression> suppressed) {
            this(result, suppressed, 0);
        }

        /** Every finding hidden, posted or listed: the count the posted body names. */
        public int suppressedCount() {
            return suppressed.size() + listedHidden;
        }
    }

    /** One hidden finding and the preference responsible. */
    public record Suppression(Finding finding, long preferenceId) {
    }

    @Inject
    LearnedPreferences preferences;

    /**
     * Applies every approved preference for the repository.
     *
     * <p>Returns the input untouched when nothing matches, so the ordinary case allocates nothing and
     * a deployment with no preferences behaves exactly as it did before this existed. A result with no posted
     * finding is still filtered when it lists some: every new finding can be out of a re-review's scope.
     */
    public Filtered apply(RepoRef repo, ReviewResult result) {
        if (result == null || (result.findings().isEmpty() && result.listed().isEmpty())) {
            return new Filtered(result, List.of());
        }
        List<LearnedPreferences.Preference> active =
                preferences.approvedFor(repo.workspace(), repo.slug());
        if (active.isEmpty()) {
            return new Filtered(result, List.of());
        }

        List<Finding> kept = new ArrayList<>();
        List<Suppression> suppressed = new ArrayList<>();
        for (Finding finding : result.findings()) {
            LearnedPreferences.Preference hiding = firstCovering(active, finding);
            if (hiding == null) {
                kept.add(finding);
            } else {
                suppressed.add(new Suppression(finding, hiding.id()));
            }
        }
        ReviewResult listedFiltered = hideListed(active, result);
        int listedHidden = result.listed().size() - listedFiltered.listed().size();
        if (suppressed.isEmpty() && listedHidden == 0) {
            return new Filtered(result, List.of());
        }
        LOG.infof("Learned preferences hid %d of %d findings and %d of %d listed", suppressed.size(),
                result.findings().size(), listedHidden, result.listed().size());
        return new Filtered(listedFiltered.withFindings(kept), suppressed, listedHidden);
    }

    /**
     * The result with the covered listed findings removed. The worker puts the {@code limitHeld} findings the round
     * limit held back first in {@code listed}, in review order (RoundLimitScope, artyomsv/code-spire#529), so each
     * covered one among them lowers {@code limitHeld}: a Major a preference hides must not hold the review for a person
     * who is not shown it.
     */
    private static ReviewResult hideListed(List<LearnedPreferences.Preference> active, ReviewResult result) {
        List<Finding> held = result.listed().subList(0, Math.min(result.limitHeld(), result.listed().size()));
        int heldHidden = held.size() - uncovered(active, held).size();
        return result.withListed(uncovered(active, result.listed())).withLimitHeld(result.limitHeld() - heldHidden);
    }

    /** The findings no active preference covers, in their order. */
    private static List<Finding> uncovered(List<LearnedPreferences.Preference> active, List<Finding> findings) {
        return findings.stream().filter(finding -> firstCovering(active, finding) == null).toList();
    }

    private static LearnedPreferences.Preference firstCovering(
            List<LearnedPreferences.Preference> active, Finding finding) {
        for (LearnedPreferences.Preference preference : active) {
            if (preference.covers(finding)) {
                return preference;
            }
        }
        return null;
    }
}
