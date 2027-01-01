package dev.codespire.orchestrator.imageregistry;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Whether a run worker gets a registry, asked before a check may have tools. */
@QuarkusTest
class UsableImageRegistryTest extends ImageRegistryFixture {

    @Inject
    ImageRegistries registries;

    @Test
    void onlyASelectedRegistryWithAReadableLoginIsUsable() throws SQLException {
        assertFalse(registries.hasUsable(), "there is none");

        registries.add(TypedRegistry.of(HOST, "", "TEST-robot", SECRET), "TEST-admin");
        assertTrue(registries.hasUsable());

        sql("UPDATE image_registry SET selected=false");
        assertFalse(registries.hasUsable(), "none is selected");

        // The secret is bound to the other fields of its row, so now it cannot be read.
        sql("UPDATE image_registry SET selected=true, username='TEST-moved'");
        assertTrue(registries.hasSelected());
        assertFalse(registries.hasUsable(), "the worker would get no login");
    }
}
