package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.SignInStartFailed;
import io.fabric8.kubernetes.client.KubernetesClient;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * On a cluster whose CNI enforces no network policy (flannel), a sign-in never runs open: its seal fails, the start
 * throws {@code network_policy_not_enforced}, and the pod and its policy are removed.
 */
@Tag("open-cluster")
class SignInOpenClusterIT {

    private String namespace;

    @AfterEach
    void removeTheNamespace() {
        ClusterUnits.deleteNamespace(namespace);
    }

    @Test
    void aClusterThatEnforcesNothingStartsNoSignIn() {
        namespace = KindCluster.newNamespace("test-open-signin");
        KubernetesSignInRuntime runtime = new KubernetesSignInRuntime(KindCluster.client(),
                ClusterUnits.config(namespace));

        SignInStartFailed failed = assertThrows(SignInStartFailed.class,
                () -> runtime.start(KubernetesSignInRuntimeIT.spec("echo TEST-must-not-run; sleep 300"),
                        line -> { }, step -> { }));

        assertEquals(SignInStartFailed.POLICY_NOT_ENFORCED, failed.reason());
        assertTrue(failed.getMessage().startsWith(UnitStart.POLICY_NOT_ENFORCED), failed.getMessage());
        KubernetesClient admin = KindCluster.client();
        assertEquals(List.of(), admin.pods().inNamespace(namespace)
                .withLabel(UnitNames.ROLE_LABEL, SignInNames.ROLE).list().getItems());
        assertEquals(List.of(), admin.network().v1().networkPolicies().inNamespace(namespace)
                .withLabel(UnitNames.ROLE_LABEL, SignInNames.ROLE).list().getItems());
    }
}
