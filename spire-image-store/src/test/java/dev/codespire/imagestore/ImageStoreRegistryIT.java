package dev.codespire.imagestore;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.command.InspectImageResponse;
import com.github.dockerjava.api.command.LoadImageCallback;
import dev.codespire.contract.work.CheckImage;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.DockerImageName;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Saves an image in a real registry and loads one into a real daemon, because a stand-in accepts what a test author
 * believes is right. One registry has the published parts and is open. The other one is the operator's, with a password.
 */
class ImageStoreRegistryIT {

    /** registry:2.8.3. */
    private static final String REGISTRY =
            "registry@sha256:a3d8aaa63ed8681a604f1dea0aa03f100d5895b6a58ace528858a7b332415373";

    private static final int PORT = 5000;

    private static final String USER = "TEST-user";

    private static final String SECRET = "TEST-SECRET-NOT-REAL";

    /** The bcrypt form of {@link #SECRET}, the only one that this registry reads. */
    private static final String PASSWORD_FILE =
            "TEST-user:$2y$05$NZMS5Nr3J56.kGl8gW05YusZS55Jid65VF9crfE8F3RTvvOxUHnaa\n";

    private static final GenericContainer<?> SOURCE = registry();

    private static final GenericContainer<?> TARGET = registry()
            .withCopyToContainer(Transferable.of(PASSWORD_FILE), "/auth/htpasswd")
            .withEnv("REGISTRY_AUTH", "htpasswd")
            .withEnv("REGISTRY_AUTH_HTPASSWD_REALM", "TEST")
            .withEnv("REGISTRY_AUTH_HTPASSWD_PATH", "/auth/htpasswd")
            .withEnv("REGISTRY_STORAGE_DELETE_ENABLED", "true");

    private static RegistryClient client;

    private static ImageStore store;

    private static CheckImage image;

    @BeforeAll
    static void start() {
        SOURCE.start();
        TARGET.start();
        client = TestNetwork.client();
        store = new ImageStore(TestNetwork::client);
        Published published = new Published(TestNetwork.SOURCE + ":" + SOURCE.getMappedPort(PORT));
        image = published.javaAndMaven();
        publish(published);
    }

    @AfterAll
    static void stop() {
        if (store != null) {
            store.close();
        }
        if (client != null) {
            client.close();
        }
        SOURCE.stop();
        TARGET.stop();
    }

    @Test
    void aSavedImageIsThereByItsDigestAndByItsTag() {
        ComposedImage composed = store.compose(image);

        String name = store.save(composed, login(SECRET), () -> true);

        assertTrue(name.endsWith("/team/spire-check@" + composed.digest()), name);
        RegistryRepository saved = RegistryRepository.own(client, login(SECRET), "spire-check", RegistryRepository.PULL);
        assertArrayEquals(composed.index(), saved.manifest(composed.digest()));
        assertArrayEquals(composed.index(), saved.manifest(composed.tag()));
        for (Platform platform : composed.platforms()) {
            assertArrayEquals(platform.manifest(), saved.manifest(Digests.of(platform.manifest())));
            assertArrayEquals(platform.config(), saved.config(Digests.of(platform.config())));
            platform.layers().forEach(layer -> assertTrue(saved.hasBlob(layer.digest())));
        }
        assertEquals(name, store.save(composed, login(SECRET), () -> true));
    }

    @Test
    void aGoodLoginPassesItsTestEachTime() {
        store.test(login(SECRET));
        store.test(login(SECRET));
    }

    @Test
    void aWrongPasswordIsARefusedLogin() {
        ComposedImage composed = store.compose(image);

        assertEquals(ImageStoreFault.REFUSED_LOGIN, assertThrows(ImageStoreException.class,
                () -> store.save(composed, login("TEST-wrong"), () -> true)).fault());
        assertEquals(ImageStoreFault.REFUSED_LOGIN,
                assertThrows(ImageStoreException.class, () -> store.test(login("TEST-wrong"))).fault());
    }

    @Test
    void aDaemonLoadsTheArchive() {
        // The one client of the test library. It is shared, so it stays open.
        DockerClient docker = DockerClientFactory.lazyClient();
        ComposedImage composed = store.compose(image);
        String arch = docker.versionCmd().exec().getArch();
        ByteArrayOutputStream archive = new ByteArrayOutputStream();
        store.writeArchive(composed, "linux", arch, archive);
        String name = "spire-check:" + image.key().substring(0, 40);

        docker.loadImageAsyncCmd(new ByteArrayInputStream(archive.toByteArray())).exec(new LoadImageCallback())
                .awaitMessage();
        try {
            InspectImageResponse loaded = docker.inspectImageCmd(name).exec();
            assertTrue(composed.isLoadedAs(loaded.getId(), "linux", arch), "the daemon's id is one that this image can have");
            assertEquals("1001", loaded.getConfig().getUser());
            assertEquals("/workspace", loaded.getConfig().getWorkingDir());
            assertEquals("PATH=/opt/spire/tools/jdk/21/bin:/opt/spire/tools/maven/3.9/bin:/usr/bin:/bin",
                    loaded.getConfig().getEnv()[0]);
            assertEquals(arch, loaded.getArch());
            assertEquals(diffIds(composed, arch), loaded.getRootFS().getLayers());
        } finally {
            docker.removeImageCmd(name).withForce(true).exec();
        }
    }

    private static List<String> diffIds(ComposedImage composed, String arch) {
        Platform platform = composed.platforms().stream().filter(each -> each.arch().equals(arch)).findFirst()
                .orElseThrow();
        List<String> diffIds = new ArrayList<>();
        Published.json(platform.config()).path("rootfs").path("diff_ids").forEach(id -> diffIds.add(id.asText()));
        return diffIds;
    }

    private static RegistryLogin login(String secret) {
        return new RegistryLogin(
                RegistryAddress.of(TestNetwork.REGISTRY + ":" + TARGET.getMappedPort(PORT), "team"), USER, secret);
    }

    /** The registry of the parts asks for no login, so this one is never sent. */
    private static void publish(Published published) {
        RegistryLogin nobody = new RegistryLogin(
                RegistryAddress.of(TestNetwork.SOURCE + ":" + SOURCE.getMappedPort(PORT), ""), USER, SECRET);
        published.blobs.values().forEach(blob -> to(nobody, blob).upload(blob.content()));
        published.manifests.forEach((digest, manifest) -> to(nobody, manifest).putManifest(digest,
                Published.json(manifest.content()).path("mediaType").asText(), manifest.content()));
    }

    private static RegistryRepository to(RegistryLogin login, Published.Document document) {
        return RegistryRepository.own(client, login, document.repository(), RegistryRepository.PULL_AND_PUSH);
    }

    /** With TLS, because nothing here calls plain HTTP. */
    private static GenericContainer<?> registry() {
        return new GenericContainer<>(DockerImageName.parse(REGISTRY))
                .withCopyToContainer(Transferable.of(TestNetwork.certificatePem()), "/tls/registry.crt")
                .withCopyToContainer(Transferable.of(TestNetwork.privateKeyPem()), "/tls/registry.key")
                .withEnv("REGISTRY_HTTP_TLS_CERTIFICATE", "/tls/registry.crt")
                .withEnv("REGISTRY_HTTP_TLS_KEY", "/tls/registry.key")
                .withExposedPorts(PORT)
                .waitingFor(Wait.forLogMessage(".*listening on .*", 1));
    }
}
