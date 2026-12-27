package dev.codespire.orchestrator.llm;

import dev.codespire.orchestrator.factory.TestPoolKeys;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;

import java.util.UUID;

/** An empty catalog of manual models, and no provider, before each test of /api/llm-models. */
abstract class LlmModelResourceFixture {

    @Inject
    LlmModelRegistry registry;

    @Inject
    LlmProviderRegistry providers;

    @Inject
    javax.sql.DataSource dataSource;

    @BeforeEach
    void clean() {
        // Providers first: the catalog's delete guard refuses to remove the default review model while
        // a default provider exists, and deleting the default provider clears it. Every @QuarkusTest class in this
        // module shares one application and one database.
        // A sibling class that leaves a provider behind — this class included, if a test fails between
        // creating a model and its provider — would otherwise make this method throw, and whether it
        // throws would depend on which class or test ran first: a green suite that depends on order.
        TestPoolKeys.eraseAll(dataSource);
        providers.list().forEach(p -> providers.delete(UUID.fromString(p.id())));
        // Catalog rows have no id and are not deletable; only manual rows are this class's to clean.
        registry.list().stream().filter(m -> m.id() != null).forEach(m -> registry.delete(UUID.fromString(m.id())));
    }
}
