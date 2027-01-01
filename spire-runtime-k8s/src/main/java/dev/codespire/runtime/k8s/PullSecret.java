package dev.codespire.runtime.k8s;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.runtime.ImagePull;
import dev.codespire.runtime.RegistryCredential;
import io.fabric8.kubernetes.api.model.OwnerReference;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.SecretBuilder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.TreeSet;

/**
 * The login for the images of one attempt's checks. The checks pod names it ({@code imagePullSecrets}), the kubelet reads
 * it, and no container has it: not as a mount and not in an environment. It is made just before the checks pod and goes
 * with the attempt ({@link VerifySecrets#of}).
 *
 * <p>Its owner is the claim of the attempt alone. A run worker of an older version that takes the attempt over does not know
 * this Secret, but it deletes the claim, and then the cluster deletes the Secret. With the anchor as a second owner the
 * cluster would wait for both, and the anchor can stay for days.
 */
final class PullSecret {
    static final String TYPE = "kubernetes.io/dockerconfigjson";
    static final String FILE = ".dockerconfigjson";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String DOCKER_HUB = "docker.io";
    private static final String OLD_DOCKER_HUB = "index.docker.io";

    private PullSecret() {
    }

    /**
     * @param unit  an attempt with a login of its own
     * @param claim the attempt's claim, as an owner
     */
    static Secret of(VerifyUnit unit, OwnerReference claim) {
        return new SecretBuilder()
                .withMetadata(unit.metadata(VerifyNames.pullSecret(unit.runId(), unit.attemptId()), UnitSecrets.SECRET_ROLE))
                .editMetadata().withOwnerReferences(claim).endMetadata()
                .withType(TYPE)
                .withImmutable(true)
                .withData(Map.of(FILE, base64(file(unit.spec().pull()))))
                .build();
    }

    private static String file(ImagePull pull) {
        RegistryCredential login = pull.login();
        ObjectNode root = JSON.createObjectNode();
        ObjectNode logins = root.putObject("auths");
        TreeSet<String> names = new TreeSet<>();
        pull.images().forEach(image -> names.add(nameFor(image)));
        for (String name : names) {
            logins.putObject(name)
                    .put("username", login.username())
                    .put("password", login.secret())
                    .put("auth", base64(login.username() + ":" + login.secret()));
        }
        return root.toString();
    }

    /**
     * The name under which the kubelet finds the login for this image, and not for the other images on its host: the host and
     * the path, with no tag and no digest. The kubelet offers a login when the host is the same and the path of the
     * image begins with the path of the name. It compares text, so {@code host/a/check} is offered for {@code host/a/check-2} too.
     * An image on Docker Hub is found in the same way: the old address of Docker Hub is only asked when no name fits. Read in
     * the releases 1.29 to 1.35:
     * <a href="https://github.com/kubernetes/kubernetes/blob/v1.29.0/pkg/credentialprovider/keyring.go">keyring.go</a>.
     *
     * @param image with its host, as each image in a registry of ours has it
     */
    static String nameFor(String image) {
        String repository = withoutTagAndDigest(image);
        int slash = repository.indexOf('/');
        if (slash < 1) {
            throw new IllegalArgumentException("an image with a login of its own names its registry");
        }
        String host = repository.substring(0, slash);
        String path = repository.substring(slash);
        // The kubelet drops one such part from a name, and not from the image.
        String kept = path.startsWith("/v1/") || path.startsWith("/v2/") ? "/v2" + path : path;
        // The kubelet reads an image on the old host as one on docker.io.
        return (host.equals(OLD_DOCKER_HUB) ? DOCKER_HUB : host) + kept;
    }

    private static String withoutTagAndDigest(String image) {
        int at = image.indexOf('@');
        String name = at < 0 ? image : image.substring(0, at);
        int colon = name.lastIndexOf(':');
        return colon > name.lastIndexOf('/') ? name.substring(0, colon) : name;
    }

    private static String base64(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }
}
