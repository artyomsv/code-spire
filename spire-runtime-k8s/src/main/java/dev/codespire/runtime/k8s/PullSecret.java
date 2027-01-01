package dev.codespire.runtime.k8s;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.runtime.RegistryCredential;
import io.fabric8.kubernetes.api.model.OwnerReference;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.SecretBuilder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;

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
                .withData(Map.of(FILE, base64(file(unit.spec().pull().login()))))
                .build();
    }

    private static String file(RegistryCredential login) {
        ObjectNode root = JSON.createObjectNode();
        ObjectNode logins = root.putObject("auths");
        for (String name : namesOf(login)) {
            logins.putObject(name)
                    .put("username", login.username())
                    .put("password", login.secret())
                    .put("auth", base64(login.username() + ":" + login.secret()));
        }
        return root.toString();
    }

    /**
     * The names under which the kubelet looks for the login. It matches the host of the image as it is written, and an image
     * on {@code docker.io} by the old address of Docker Hub alone. An image that names the API host of Docker Hub is for
     * the kubelet a registry like any other, so that host is there too.
     */
    static List<String> namesOf(RegistryCredential login) {
        return login.isForDockerHub() ? List.of(RegistryCredential.DOCKER_HUB_LOGIN, RegistryCredential.DOCKER_HUB_API)
                : List.of(login.registry());
    }

    private static String base64(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }
}
