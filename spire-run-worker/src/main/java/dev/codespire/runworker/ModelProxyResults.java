package dev.codespire.runworker;

import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.runtime.ImageReadFailure;
import dev.codespire.runtime.ImageReadFailure.Category;
import dev.codespire.runtime.ModelProxyReport;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunRuntime;
import org.jboss.logging.Logger;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * What a unit's model proxy saw, and what it says about a run whose agent failed (harness reviews step 3).
 *
 * <p>Like {@link EgressResults}, it decides the cause only for a run that failed anyway, and it comes first: a 401 on a
 * model call is the vendor refusing the credential, and {@code CREDENTIAL_REJECTED} is what marks that member of the
 * harness credential pool ({@code RunCredentialFeedback}). A refused path is a harness calling something its arm does
 * not declare; the proxy logs it as a fixed token, never its target, and that token is what the detail names. A 403
 * is neither: it can be a challenge or an entitlement answer, the run keeps the adapter's own cause
 * and detail, and marking would retire a healthy seat until an operator replaces it.
 */
final class ModelProxyResults {

    private static final Logger LOG = Logger.getLogger(ModelProxyResults.class);

    /** How many refused paths a failure detail names. */
    private static final int PATHS_NAMED = 3;

    private ModelProxyResults() {
    }

    /** Read once the agent is gone. A failed read is not a run fault: the run is decided without it. */
    static ModelProxyReport read(RunRuntime runtime, RunHandle handle) {
        try {
            return runtime.modelProxyOf(handle);
        } catch (RuntimeException e) {
            LOG.warnf("run %s: the model proxy's record could not be read (%s); the run is decided without it",
                    handle.runId(), e.getClass().getSimpleName());
            return ModelProxyReport.NONE;
        }
    }

    /**
     * Why a unit's model proxy cannot start, asked BEFORE the unit is created: the runtime would otherwise find out
     * after init had cloned, leaving a half-built unit behind and reporting a runtime fault. Empty for a unit with no
     * model proxy, which is never held up by its image. The image is looked up with the same pull a run uses.
     */
    static Optional<String> imageMissing(RunRuntime runtime, dev.codespire.runtime.RunUnitSpec unit) {
        if (unit == null || unit.modelProxy() == null) {
            return Optional.empty();
        }
        String image = unit.modelProxy().image();
        try {
            runtime.describeImage(image);
            return Optional.empty();
        } catch (RuntimeException e) {
            return Optional.of(imageFailureDetail(e));
        }
    }

    private static String imageFailureDetail(RuntimeException failure) {
        Category category = Category.UNKNOWN;
        Integer status = null;
        if (failure instanceof ImageReadFailure fault) {
            category = fault.category();
            status = fault.status();
        }
        String problem = switch (category) {
            case NOT_FOUND -> "the model proxy image was not found";
            case UNKNOWN -> "the model proxy image could not be found or read. Build it or name one that can be pulled";
            default -> "the registry could not be read for the model proxy image";
        };
        return problem + " (" + ModelProxyImageCheck.VARIABLE + ", category=" + category
                + (status == null ? "" : ", HTTP " + status) + ")";
    }

    /**
     * The cause and detail of a failed run the model proxy explains, or empty when it explains nothing. Only a 401 on
     * {@code modelCallPaths}, the routes the run's harness named as its model calls, is a refused credential.
     */
    static Optional<Explained> explain(ModelProxyReport report, Set<String> modelCallPaths, String agentDetail) {
        int rejected = report.rejectedOn(modelCallPaths);
        if (rejected > 0) {
            return Optional.of(new Explained(RunFailureCause.CREDENTIAL_REJECTED,
                    "the model vendor refused the run's credential (" + rejected
                            + " model call(s) answered 401); then: " + agentDetail));
        }
        int limited = report.rateLimitedOn(modelCallPaths);
        if (limited > 0) {
            return Optional.of(new Explained(RunFailureCause.CREDENTIAL_RATE_LIMITED,
                    "the model vendor limited the run's credential (" + limited
                            + " model call(s) answered 429); then: " + agentDetail));
        }
        List<String> refused = report.refusedPaths();
        if (refused.isEmpty()) {
            return Optional.empty();
        }
        String named = String.join(", ", refused.subList(0, Math.min(PATHS_NAMED, refused.size())));
        String more = refused.size() > PATHS_NAMED ? " and " + (refused.size() - PATHS_NAMED) + " more" : "";
        return Optional.of(new Explained(RunFailureCause.BLOCKED_EGRESS, "the model proxy refused a request the"
                + " harness does not declare (" + named + more + "); then: " + agentDetail));
    }

    /**
     * The vendor's id for the run's last model call, as {@code "; last model request: …"}, or nothing. The last one, not
     * surely the one that failed: an agent may make calls side by side.
     */
    static String lastRequest(ModelProxyReport report, Set<String> modelCallPaths) {
        return report.lastRequestOn(modelCallPaths).map(id -> "; last model request: " + id).orElse("");
    }

    record Explained(RunFailureCause cause, String detail) {
    }
}
