package dev.codespire.orchestrator.imageregistry;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.image.ImageRegistryConnection;
import dev.codespire.contract.image.SealedImageRegistry;
import dev.codespire.encryption.EncryptionService;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The selected registry on its way to a run worker. */
@QuarkusTest
class SealedImageRegistriesTest extends ImageRegistryFixture {

    private static final String ACTOR = "TEST-admin";

    @Inject
    ImageRegistries registries;

    @Inject
    SealedImageRegistries sealed;

    @Inject
    EncryptionService encryption;

    @Inject
    ObjectMapper mapper;

    @Test
    void noneIsSelected() throws SQLException {
        assertEquals(Optional.empty(), selected("TEST-run"));
    }

    @Test
    void theSelectedRegistryOpensOnlyForItsRun() throws Exception {
        registries.add(TypedRegistry.of("a.invalid", "", "TEST-first", SECRET), ACTOR);
        UUID id = idOf(registries.add(TypedRegistry.of("b.invalid", "team", "TEST-second", SECRET), ACTOR), "b.invalid");
        registries.select(id, ACTOR);

        SealedImageRegistry message = selected("TEST-run").orElseThrow();

        assertEquals(id, message.id());
        assertEquals(new ImageRegistryConnection(id, 1, "b.invalid", "team", "TEST-second", SECRET),
                mapper.readValue(encryption.decryptString(message.connection(), "run-registry:TEST-run"),
                        ImageRegistryConnection.class));
        assertThrows(IllegalStateException.class,
                () -> encryption.decryptString(message.connection(), SealedImageRegistry.aadForRun("TEST-other")));
    }

    @Test
    void aSaveRaisesTheRevisionThatTravels() throws SQLException {
        UUID id = idOf(registries.add(TypedRegistry.of(HOST, "", "TEST-robot", SECRET), ACTOR), HOST);
        registries.change(new ImageRegistries.Edit(id, 1, TypedRegistry.of(HOST, "team", "TEST-robot", SECRET)), ACTOR);

        assertEquals(2, selected("TEST-run").orElseThrow().revision());
    }

    @Test
    void aSecretThatCannotBeReadIsNotSentAndTheLogSaysIt() throws SQLException {
        registries.add(TypedRegistry.of(HOST, "", "TEST-robot", SECRET), ACTOR);
        sql("UPDATE image_registry SET username = 'TEST-moved'");

        assertEquals(Optional.empty(), selected("TEST-run"));
        assertTrue(registries.hasSelected());
        assertTrue(logged().stream().anyMatch(line -> line.contains("cannot be used, so no run worker gets it")));
        assertFalse(logged().stream().anyMatch(line -> line.contains("TEST-moved")));
    }

    @Test
    void anAddressThatIsNotAcceptedIsNotSent() throws SQLException {
        registries.add(TypedRegistry.of(HOST, "", "TEST-robot", SECRET), ACTOR);
        sql("UPDATE image_registry SET host = 'TEST/not a host'");

        assertEquals(Optional.empty(), selected("TEST-run"));
        assertTrue(logged().stream().anyMatch(line -> line.contains("cannot be used, so no run worker gets it")));
        assertFalse(logged().stream().anyMatch(line -> line.contains("not a host")));
    }

    private Optional<SealedImageRegistry> selected(String runId) throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            return sealed.selected(c, runId);
        }
    }

    private static UUID idOf(List<ImageRegistries.Shown> shown, String host) {
        return shown.stream().filter(row -> row.host().equals(host)).findFirst().orElseThrow().id();
    }
}
