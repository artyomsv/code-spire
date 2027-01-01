package dev.codespire.runworker;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.image.ImageRegistryConnection;
import dev.codespire.contract.image.SealedImageRegistry;
import dev.codespire.contract.work.CheckImage;
import dev.codespire.contract.work.ToolBlock;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.imagestore.ComposedImage;
import dev.codespire.imagestore.ImageStore;
import dev.codespire.imagestore.Platform;
import dev.codespire.imagestore.RegistryLogin;
import dev.codespire.runtime.LocalImages;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertThrows;

/** The images of checks with a store that calls nobody, a daemon that is a map, and a registry that does not exist. */
abstract class CheckImagesCase {

    static final String AGENT = "TEST-agent-image";

    static final String HOST = "registry.invalid";

    static final String SECRET = "TEST-registry-secret-0123456789";

    static final BooleanSupplier GO_ON = () -> true;

    static final CheckImage JDK = withTool("jdk21", '1');

    static final CheckImage NODE = withTool("node22", '2');

    final ObjectMapper mapper = new ObjectMapper();

    final EncryptionService encryption = new EncryptionService(EncryptionService.generateKeysetBase64());

    final MadeImages store = new MadeImages();

    final Daemon daemon = new Daemon();

    /** Null for an arm that keeps no images. */
    LocalImages local = daemon;

    final CheckImages images = new CheckImages();

    RunCommand.VerifyWork command = HeldBuildFixture.checkOf(HeldRunLauncherTest.COMMAND);

    private static CheckImage withTool(String id, char digit) {
        return new CheckImage("registry.invalid/test/base@sha256:" + "0".repeat(64), List.of(new ToolBlock(id,
                "registry.invalid/test/" + id + "@sha256:" + String.valueOf(digit).repeat(64),
                List.of("/opt/spire/tools/" + id + "/bin"), Map.of())));
    }

    @BeforeEach
    void wire() {
        images.store = store;
        images.runtime = new RunLauncherTest.FakeRuntime() {
            @Override
            public Optional<LocalImages> localImages() {
                return Optional.ofNullable(local);
            }
        };
        images.registries = new CheckRegistries();
        images.registries.mapper = mapper;
        images.registries.encryption = encryption;
    }

    @AfterEach
    void forgetTheLogin() {
        LiveSecrets.forget(LiveSecrets.ofCheck(command));
    }

    /** One command for each image. */
    RunCommand.VerifyWork checks(CheckImage... each) {
        return checksWithin(60, each);
    }

    /** As the orchestrator sends them. */
    RunCommand.VerifyWork checksWithin(long seconds, CheckImage... each) {
        List<String> commands = List.of(each).stream().map(image -> "TEST-check").toList();
        command = new RunCommand.VerifyWork(command.runId(), command.work(), command.attemptId(), command.head(), commands,
                seconds).withImages(List.of(each)).forImageMakers();
        return command;
    }

    SealedImageRegistry sealed(String runId) {
        UUID id = UUID.randomUUID();
        ImageRegistryConnection open = new ImageRegistryConnection(id, 1, HOST, "team", "TEST-robot", SECRET);
        try {
            return new SealedImageRegistry(id, 1,
                    encryption.encryptString(mapper.writeValueAsString(open), SealedImageRegistry.aadForRun(runId)));
        } catch (JsonProcessingException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    NoCheckImages.Why refusalOf(RunCommand.VerifyWork refused) {
        return assertThrows(NoCheckImages.class,
                () -> images.resolve(refused, AGENT, GO_ON)).why();
    }

    /** The configuration that the made image has, so its id in the daemon. */
    static String idOf(CheckImage image) {
        return digest(image.key());
    }

    static String digest(String text) {
        try {
            return "sha256:" + HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static String savedAs(CheckImage image) {
        return HOST + "/team/spire-check@" + digest("index " + image.key());
    }

    static final class MadeImages extends CheckImageStore {

        final List<CheckImage> composed = new CopyOnWriteArrayList<>();

        final List<String> saved = new CopyOnWriteArrayList<>();

        /** Runs in the thread that makes the image. */
        volatile Runnable duringCompose = () -> { };

        volatile RuntimeException saveFails;

        MadeImages() {
            super((ImageStore) null);
        }

        @Override
        ComposedImage compose(CheckImage image) {
            duringCompose.run();
            composed.add(image);
            return new ComposedImage(image.key(), digest("index " + image.key()), new byte[0], List.of(new Platform("linux",
                    "amd64", new byte[] {1}, image.key().getBytes(StandardCharsets.UTF_8), List.of())));
        }

        @Override
        String save(ComposedImage image, RegistryLogin login) {
            if (saveFails != null) {
                throw saveFails;
            }
            saved.add(image.key());
            return login.address().host() + "/" + login.address().pathPrefix() + "/spire-check@" + image.digest();
        }

        @Override
        void writeArchive(ComposedImage image, DaemonPlatform platform, OutputStream out) {
            byte[] archive = image.key().getBytes(StandardCharsets.UTF_8);
            ((ByteArrayOutputStream) out).write(archive, 0, archive.length);
        }

        @Override
        void close() {
            // It has no connections.
        }
    }

    /** Gives an image the digest of its archive as the id, as a daemon gives the digest of the configuration. */
    static final class Daemon implements LocalImages {

        final Map<String, String> names = new HashMap<>();

        final List<String> loads = new CopyOnWriteArrayList<>();

        /** The time that the last load was given. */
        volatile Duration limit;

        /** What somebody else gives the name to, right after a load. */
        String renamedTo;

        @Override
        public Optional<String> find(String key) {
            return Optional.ofNullable(names.get(key));
        }

        @Override
        public String load(String key, Consumer<OutputStream> archive, Duration limit) {
            ByteArrayOutputStream taken = new ByteArrayOutputStream();
            archive.accept(taken);
            this.limit = limit;
            loads.add(key);
            names.put(key, renamedTo == null ? digest(taken.toString(StandardCharsets.UTF_8)) : renamedTo);
            return names.get(key);
        }

        @Override
        public String os() {
            return "linux";
        }

        @Override
        public String arch() {
            return "amd64";
        }
    }
}
