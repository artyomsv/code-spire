package dev.codespire.orchestrator.work;

import dev.codespire.contract.review.TokenType;
import dev.codespire.contract.work.PayWith;
import dev.codespire.orchestrator.factory.BuildDefaults;
import dev.codespire.orchestrator.factory.CheckTools;
import dev.codespire.orchestrator.factory.HarnessCatalogues;
import dev.codespire.orchestrator.factory.ToolchainImages;
import dev.codespire.orchestrator.llm.LlmModelPricer;
import dev.codespire.orchestrator.llm.LlmModelRegistry;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * What the dispatch will ask of a build setup, asked before an approval is opened on it or a draft is bought with it,
 * from the database alone. Without this, disabling a model after the setup was saved still produced a decision whose
 * build was already refused.
 */
@ApplicationScoped
class BuildSetupChecks {

    @Inject
    LlmModelRegistry models;

    @Inject
    LlmModelPricer pricer;

    @Inject
    HarnessCatalogues catalogues;

    @Inject
    CheckTools tools;

    /** @return why a build of this setup may not run, or null when it may */
    String refusal(BuildDefaults.Defaults setup) {
        if (!setup.set()) return "build_defaults_missing";
        Optional<String> noImages = tools.refusal(setup);
        if (noImages.isPresent()) return noImages.orElseThrow();
        boolean subscription = PayWith.SUBSCRIPTION.equals(setup.payWith());
        try {
            // A subscription is not priced per token, so the price list neither enables nor blocks it.
            if (!subscription && models.isDisabled(setup.model())) return "model_disabled";
            List<TokenType> unpriced = subscription ? List.of() : pricer.unpricedTypes(setup.model(), setup.harness());
            if (!unpriced.isEmpty()) return "model_pricing_incomplete:"
                    + unpriced.stream().map(Enum::name).collect(Collectors.joining(","));
            // The setup was checked against the image it was saved for; the harness may run another now.
            return catalogues.refusal(setup.image(), setup.model(), setup.effort()).orElse(null);
        } catch (LlmModelRegistry.CatalogueUnavailable unavailable) {
            return "catalogue_unavailable";
        }
    }

    /**
     * The same for an item whose specification and plan are written first (M4 slice 3). Those runs use the harness's own
     * image and the build may use another, and both need the setup's model and level: a draft whose build is refused
     * would be paid for nothing.
     */
    String draftRefusal(BuildDefaults.Defaults setup) {
        String build = refusal(setup);
        if (build != null || setup.toolchain() == null) return build;
        return catalogues.refusal(setup.harness(), setup.model(), setup.effort()).orElse(null);
    }

    /** Whether this refusal was decided without asking the forge, the tracker or the agent. */
    static boolean settledLocally(String reason) {
        return reason.equals("build_defaults_missing") || reason.equals("model_disabled")
                || reason.equals("catalogue_unavailable") || reason.equals(ToolchainImages.UNCONFIGURED)
                || reason.startsWith("model_pricing_incomplete:") || CheckTools.isRefusal(reason);
    }
}
