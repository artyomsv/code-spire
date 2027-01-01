package dev.codespire.orchestrator.imageregistry;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.image.ImageRegistryConnection;
import dev.codespire.contract.image.SealedImageRegistry;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.imagestore.RegistryLogin;
import dev.codespire.orchestrator.imageregistry.ImageRegistryRows.RegistryRow;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Optional;

/** The selected image registry as a run worker gets it: encrypted for one command. */
@ApplicationScoped
public class SealedImageRegistries {

    private static final Logger LOG = Logger.getLogger(SealedImageRegistries.class);

    @Inject
    ImageRegistryRows rows;

    @Inject
    ImageRegistryCipher cipher;

    @Inject
    EncryptionService encryption;

    @Inject
    ObjectMapper mapper;

    /**
     * The selected registry for a command of this run. Empty when none is selected, and also when its saved secret cannot
     * be read or its address is not accepted, which the log says.
     */
    public Optional<SealedImageRegistry> selected(Connection c, String runId) throws SQLException {
        Optional<RegistryRow> selected = rows.selected(c);
        if (selected.isEmpty()) {
            return Optional.empty();
        }
        RegistryRow row = selected.orElseThrow();
        Optional<RegistryLogin> login = cipher.open(row);
        if (login.isEmpty()) {
            LOG.warnf("The saved login of image registry %s cannot be used, so no run worker gets it", row.id());
        }
        return login.map(open -> sealed(row, open, SealedImageRegistry.aadForRun(runId)));
    }

    private SealedImageRegistry sealed(RegistryRow row, RegistryLogin login, String aad) {
        ImageRegistryConnection open = new ImageRegistryConnection(row.id(), row.revision(), login.address().host(),
                login.address().pathPrefix(), login.username(), login.secret());
        try {
            return new SealedImageRegistry(row.id(), row.revision(),
                    encryption.encryptString(mapper.writeValueAsString(open), aad));
        } catch (JsonProcessingException impossible) {
            // Not chained: its text could hold a part of the value.
            throw new IllegalStateException("image registry " + row.id() + " could not be written as JSON");
        }
    }
}
