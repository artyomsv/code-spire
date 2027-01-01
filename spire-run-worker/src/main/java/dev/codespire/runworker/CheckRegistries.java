package dev.codespire.runworker;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.image.ImageRegistryConnection;
import dev.codespire.contract.image.SealedImageRegistry;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.imagestore.RegistryAddress;
import dev.codespire.imagestore.RegistryLogin;
import dev.codespire.secrets.SecretScrub;
import dev.codespire.secrets.WithoutText;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

/** Opens the image registry that a check's command brought. The login stays in memory, and only while the check lasts. */
@ApplicationScoped
public class CheckRegistries {

    private static final Logger LOG = Logger.getLogger(CheckRegistries.class);

    @Inject
    ObjectMapper mapper;

    @Inject
    EncryptionService encryption;

    /**
     * The login, which no log line holds from here on. Empty when the command has none, and also when it cannot be opened,
     * which the log says.
     */
    Optional<RegistryLogin> open(RunCommand.VerifyWork command) {
        SealedImageRegistry sealed = command.registry();
        if (sealed == null) {
            return Optional.empty();
        }
        try {
            ImageRegistryConnection open = opened(sealed, command.runId());
            LiveSecrets.register(LiveSecrets.ofCheck(command) + LiveSecrets.REGISTRY, () -> SecretScrub.of(
                    List.of(new SecretScrub.Credential(open.username(), open.secret()))));
            return Optional.of(new RegistryLogin(RegistryAddress.of(open.host(), open.pathPrefix()), open.username(),
                    open.secret()));
        } catch (RuntimeException | IOException unusable) {
            // Without its text: that of a parser can hold a part of what it read, and that is the login.
            LOG.warnf(WithoutText.of(unusable), "verify %s for %s: the login of image registry %s could not be opened",
                    command.attemptId(), command.runId(), sealed.id());
            return Optional.empty();
        }
    }

    /** The outside of the message is not encrypted, so it must say the same as the inside. */
    private ImageRegistryConnection opened(SealedImageRegistry sealed, String runId) throws IOException {
        ImageRegistryConnection open = mapper.readValue(
                encryption.decryptString(sealed.connection(), SealedImageRegistry.aadForRun(runId)), ImageRegistryConnection.class);
        if (!open.id().equals(sealed.id()) || open.revision() != sealed.revision()) {
            throw new IllegalArgumentException("the message names another registry than its connection");
        }
        return open;
    }
}
