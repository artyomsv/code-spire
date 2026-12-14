package dev.codespire.orchestrator.factory;

import dev.codespire.contract.event.HarnessImageResult;
import dev.codespire.contract.llm.HarnessPolicy;
import dev.codespire.llmcatalog.CatalogHarnessEfforts;
import dev.codespire.orchestrator.llm.catalog.LlmModelCatalog;
import dev.codespire.orchestrator.llm.catalog.ResolvedModel;

import java.util.ArrayList;
import java.util.List;

/**
 * The models a harness whose CLI cannot list them is offered: every enabled model of the vendor whose key pays it
 * (manual models first, then the catalog), in the resolver's order, each at the thinking levels the catalog states for
 * it and the harness's adapter takes.
 */
final class CatalogModelOffer {

    /** A model the catalog states no thinking levels for. */
    private static final CatalogHarnessEfforts NO_LEVELS = new CatalogHarnessEfforts(List.of(), null);

    private CatalogModelOffer() {
    }

    static List<HarnessImageResult.Model> of(String harness, LlmModelCatalog models) {
        // A harness with no key kind pays with no vendor's key, so it is offered nothing.
        String vendor = HarnessPolicy.keyKind(harness).orElse(null);
        List<HarnessImageResult.Model> offer = new ArrayList<>();
        for (ResolvedModel model : effective(harness, models)) {
            if (model.enabled() && model.type().equals(vendor)) {
                CatalogHarnessEfforts levels = models.harnessEfforts(model).orElse(NO_LEVELS);
                List<String> taken = levels.efforts().stream()
                        .filter(level -> HarnessPolicy.takesEffort(harness, level)).toList();
                offer.add(new HarnessImageResult.Model(model.name(), model.label(), levels.defaultEffort(), taken, true,
                        offer.size()));
            }
        }
        return List.copyOf(offer);
    }

    private static List<ResolvedModel> effective(String harness, LlmModelCatalog models) {
        try {
            return models.effective();
        } catch (LlmModelCatalog.CatalogueReadFailed unreadable) {
            // The same failure a lost harness_catalogue read is: callers already refuse on it.
            throw new IllegalStateException("The model catalogue for " + harness + " could not be read", unreadable);
        }
    }
}
