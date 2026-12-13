package dev.codespire.orchestrator.readmodel;

import dev.codespire.orchestrator.llm.catalog.LlmModelCatalog;
import dev.codespire.orchestrator.llm.catalog.ResolvedModel;
import org.jboss.logging.Logger;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * The LLM vendor badge of a review's model, manual models first, then the catalog; null when nobody has the model, when
 * there is no model yet, or when the manual tables cannot be read (a badge is not worth failing the reviews list over).
 * Each model is asked once per instance, so one list read asks once per distinct model, not once per row.
 */
final class VendorBadges {

    private static final Logger LOG = Logger.getLogger(VendorBadges.class);

    private final LlmModelCatalog catalog;
    private final Map<String, Optional<ResolvedModel>> answered = new HashMap<>();

    VendorBadges(LlmModelCatalog catalog) {
        this.catalog = catalog;
    }

    String typeOf(String model) {
        if (model == null || model.isBlank()) {
            return null;
        }
        return resolved(model).map(ResolvedModel::type).orElse(null);
    }

    /** The model this recorded name stands for: an alias answers its model's own name, an unknown name itself. */
    String modelIdOf(String model) {
        return resolved(model).map(ResolvedModel::name).orElse(model);
    }

    /** An unknown model or a fault answers empty, and empty is remembered too. */
    private Optional<ResolvedModel> resolved(String model) {
        return answered.computeIfAbsent(model, this::resolve);
    }

    private Optional<ResolvedModel> resolve(String model) {
        try {
            return catalog.resolve(model);
        } catch (LlmModelCatalog.CatalogueReadFailed unreadable) {
            LOG.debugf("vendor badge unknown for model %s: the model tables could not be read", model);
            return Optional.empty();
        }
    }
}
