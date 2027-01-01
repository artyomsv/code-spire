package dev.codespire.runtime.docker;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.model.AuthConfig;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.HostConfig;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import com.github.dockerjava.api.model.PushResponseItem;
import dev.codespire.runtime.RegistryCredential;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;

/** A real registry with a password, on a loopback port: the one place a daemon reaches without TLS by default. */
final class PasswordRegistry implements AutoCloseable {
    static final String PASSWORD = "TEST-SECRET-NOT-REAL";
    private static final String USER = "TEST-user";
    private static final String IMAGE =
            "registry@sha256:a3d8aaa63ed8681a604f1dea0aa03f100d5895b6a58ace528858a7b332415373";
    /** The password above, as the registry reads it. */
    private static final String PASSWORD_FILE = USER + ":$2y$05$NZMS5Nr3J56.kGl8gW05YusZS55Jid65VF9crfE8F3RTvvOxUHnaa\n";
    private static final ExposedPort PORT = ExposedPort.tcp(5000);
    private static final String TAG = "TEST";
    private static final String MANIFESTS = "application/vnd.oci.image.index.v1+json, application/vnd.oci.image.manifest.v1+json, "
            + "application/vnd.docker.distribution.manifest.list.v2+json, application/vnd.docker.distribution.manifest.v2+json";

    private final DockerClient client;
    private final String container;
    private final String host;

    private PasswordRegistry(DockerClient client, String container) {
        this.client = client;
        this.container = container;
        this.host = "127.0.0.1:" + client.inspectContainerCmd(container).exec().getNetworkSettings().getPorts()
                .getBindings().get(PORT)[0].getHostPortSpec();
    }

    static PasswordRegistry start(DockerRunRuntime runtime) throws Exception {
        runtime.ensureImage(IMAGE);
        DockerClient client = runtime.client();
        String id = client.createContainerCmd(IMAGE)
                .withEnv("REGISTRY_AUTH=htpasswd", "REGISTRY_AUTH_HTPASSWD_REALM=TEST",
                        "REGISTRY_AUTH_HTPASSWD_PATH=/auth/htpasswd")
                .withExposedPorts(PORT)
                .withHostConfig(HostConfig.newHostConfig()
                        .withPortBindings(new PortBinding(Ports.Binding.bindIp("127.0.0.1"), PORT)))
                .exec().getId();
        try {
            client.copyArchiveToContainerCmd(id).withRemotePath("/")
                    .withTarInputStream(new ByteArrayInputStream(passwordArchive())).exec();
            client.startContainerCmd(id).exec();
            PasswordRegistry registry = new PasswordRegistry(client, id);
            registry.awaitAnswer();
            return registry;
        } catch (Exception | Error notStarted) {
            client.removeContainerCmd(id).withForce(true).withRemoveVolumes(true).exec();
            throw notStarted;
        }
    }

    private static byte[] passwordArchive() throws IOException {
        byte[] file = PASSWORD_FILE.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(bytes)) {
            tar.putArchiveEntry(new TarArchiveEntry("auth/"));
            tar.closeArchiveEntry();
            TarArchiveEntry entry = new TarArchiveEntry("auth/htpasswd");
            entry.setSize(file.length);
            tar.putArchiveEntry(entry);
            tar.write(file);
            tar.closeArchiveEntry();
        }
        return bytes.toByteArray();
    }

    private void awaitAnswer() throws InterruptedException {
        HttpRequest question = HttpRequest.newBuilder(URI.create("http://" + host + "/v2/")).timeout(Duration.ofSeconds(5)).build();
        try (HttpClient http = HttpClient.newHttpClient()) {
            for (int i = 0; i < 60; i++) {
                if (isLocked(http, question)) return;
                Thread.sleep(500);
            }
        }
        throw new AssertionError("the registry never asked for a password");
    }

    private static boolean isLocked(HttpClient http, HttpRequest question) throws InterruptedException {
        try {
            return http.send(question, HttpResponse.BodyHandlers.discarding()).statusCode() == HttpURLConnection.HTTP_UNAUTHORIZED;
        } catch (IOException notYet) {
            return false;
        }
    }

    RegistryCredential login(String password) {
        return new RegistryCredential(host, USER, password);
    }

    /** A reference that the registry does not have. */
    String absentImage() {
        return host + "/test/check@sha256:" + "0".repeat(64);
    }

    /** Saves the image under a name of its own and removes it from the daemon. @return its name by digest */
    String save(String image) throws InterruptedException {
        String repository = host + "/test/check";
        client.tagImageCmd(image, repository, TAG).exec();
        PushAnswer answer = client.pushImageCmd(repository).withTag(TAG)
                .withAuthConfig(new AuthConfig().withRegistryAddress(host).withUsername(USER).withPassword(PASSWORD))
                .exec(new PushAnswer());
        answer.awaitCompletion();
        if (answer.error != null) throw new AssertionError("the push failed: " + answer.error);
        String byDigest = repository + "@" + savedDigest();
        remove(repository + ":" + TAG);
        remove(byDigest);
        requireAbsent(byDigest);
        return byDigest;
    }

    /**
     * Asked of the registry, and not of the daemon. With the containerd image store the daemon names the digest of the
     * index for each tag, pushed or not. It has one platform of that index only, so it pushes the manifest of that one,
     * which has another digest.
     */
    private String savedDigest() throws InterruptedException {
        String login = Base64.getEncoder().encodeToString((USER + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
        HttpRequest question = HttpRequest.newBuilder(URI.create("http://" + host + "/v2/test/check/manifests/" + TAG)).HEAD()
                .timeout(Duration.ofSeconds(5)).header("Authorization", "Basic " + login).header("Accept", MANIFESTS).build();
        try (HttpClient http = HttpClient.newHttpClient()) {
            HttpResponse<Void> answer = http.send(question, HttpResponse.BodyHandlers.discarding());
            if (answer.statusCode() != HttpURLConnection.HTTP_OK) {
                throw new AssertionError("the registry does not have the pushed image: " + answer.statusCode());
            }
            return answer.headers().firstValue("Docker-Content-Digest").orElseThrow();
        } catch (IOException noAnswer) {
            throw new AssertionError("the registry did not say which image it has", noAnswer);
        }
    }

    /** An image that stays here needs no pull, and then no test would prove the login. */
    private void requireAbsent(String name) {
        try {
            client.inspectImageCmd(name).exec();
        } catch (NotFoundException absent) {
            return;
        }
        throw new AssertionError("the daemon still has " + name);
    }

    /** A push that fails ends as one that works, with the error in one of its items. */
    private static final class PushAnswer extends ResultCallback.Adapter<PushResponseItem> {
        private volatile String error;

        @Override
        public void onNext(PushResponseItem item) {
            if (item.isErrorIndicated()) error = item.toString();
        }
    }

    /** From the daemon, not from the registry. */
    void remove(String name) {
        try {
            client.removeImageCmd(name).exec();
        } catch (NotFoundException alreadyGone) {
            // The daemon removes the digest of a repository together with its last tag.
        }
    }

    /** It takes a connection and never answers it. */
    void fallSilent() {
        client.pauseContainerCmd(container).exec();
    }

    /** A paused container cannot be removed. */
    void answerAgain() {
        client.unpauseContainerCmd(container).exec();
    }

    @Override
    public void close() {
        client.removeContainerCmd(container).withForce(true).withRemoveVolumes(true).exec();
    }
}
