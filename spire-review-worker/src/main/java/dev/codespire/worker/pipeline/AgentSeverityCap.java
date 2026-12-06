package dev.codespire.worker.pipeline;

import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.RepoAgent;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.Severity;
import org.jboss.logging.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The repository agent severity cap (review agents, spec §1), enforced in code. A repository agent's finding is at most
 * MINOR, or MAJOR when its file is {@code blocking}; only the built-in agents may give BLOCKER.
 *
 * <p>In Economy every agent runs in one call, so the {@code agent} tag is model text. The cap therefore fails closed:
 * when any repository agent was in the prompt, a finding whose tag is missing, or is neither a built-in name nor a
 * selected agent's, is capped as a non-blocking repository agent's. Stated residual: a repository agent's finding the
 * model tags with a built-in name escapes the cap (docs/UNVERIFIED.md). With no repository agent in the prompt nothing
 * is capped here, so a review of a repository with no agents is graded exactly as before.
 *
 * <p>Both review paths call it right after {@link RuleSeverityCap}, before the scope bound and before the result is
 * stored.
 */
final class AgentSeverityCap {

    private static final Logger LOG = Logger.getLogger(AgentSeverityCap.class);

    private AgentSeverityCap() {
    }

    /**
     * @param agents the repository agents in the prompt, each with whether it is blocking; empty when there were none
     * @return the result with every capped finding at or below its cap; the result itself when nothing was lowered
     */
    static ReviewResult apply(ReviewResult result, Map<String, Boolean> agents) {
        if (agents.isEmpty() || result.findings() == null || result.findings().isEmpty()) {
            return result;
        }
        List<Finding> capped = new ArrayList<>();
        int lowered = 0;
        for (Finding finding : result.findings()) {
            Severity cap = capFor(finding, agents);
            boolean above = cap != null && finding.severity() != null && finding.severity().ordinal() < cap.ordinal();
            capped.add(above ? finding.withSeverity(cap) : finding);
            lowered += above ? 1 : 0;
        }
        LOG.debugf("Agent severity cap: %d of %d findings lowered", lowered, result.findings().size());
        return lowered == 0 ? result : result.withFindings(capped);
    }

    /**
     * The highest severity a finding may keep, or null for a built-in agent's finding. A merged finding's tag names
     * every agent that found it, comma-separated ({@code FindingMerge}); it takes the highest cap among them, so a
     * built-in name among them means no cap.
     */
    static Severity capFor(Finding finding, Map<String, Boolean> agents) {
        String tag = finding.agent() == null ? "" : finding.agent();
        Severity highest = Severity.MINOR;
        for (String name : tag.split(",", -1)) {
            Severity cap = capForName(name.strip(), agents);
            if (cap == null) {
                return null;
            }
            highest = cap.ordinal() < highest.ordinal() ? cap : highest;
        }
        return highest;
    }

    /** One agent name's cap: none for a built-in, MAJOR for a blocking repository agent, else MINOR. */
    private static Severity capForName(String agent, Map<String, Boolean> agents) {
        if (RepoAgent.BUILT_IN.contains(agent)) {
            return null;
        }
        return Boolean.TRUE.equals(agents.get(agent)) ? Severity.MAJOR : Severity.MINOR;
    }
}
