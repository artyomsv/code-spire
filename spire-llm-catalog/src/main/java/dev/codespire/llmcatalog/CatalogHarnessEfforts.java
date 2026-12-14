package dev.codespire.llmcatalog;

import java.util.List;

/**
 * The thinking levels a harness may run this model at, lowest first, and the level the harness uses when none is
 * chosen. Only for a harness that takes its models from this catalog: one whose image lists its models lists their
 * levels too. Apart from {@link CatalogApiDialect#reasoningEffort()}, which is what the review path's own API call sends.
 */
public record CatalogHarnessEfforts(List<String> efforts, String defaultEffort) {

    public CatalogHarnessEfforts {
        efforts = efforts == null ? List.of() : List.copyOf(efforts);
    }
}
