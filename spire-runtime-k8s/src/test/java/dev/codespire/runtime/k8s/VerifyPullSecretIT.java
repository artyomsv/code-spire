package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.EnterpriseEnvironment;
import dev.codespire.runtime.ImagePull;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.PublishEnd;
import dev.codespire.runtime.RegistryCredential;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.VerifyRun;
import dev.codespire.runtime.VerifyUnitSpec;
import io.fabric8.kubernetes.api.model.LocalObjectReference;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.ServiceAccount;
import io.fabric8.kubernetes.api.model.ServiceAccountBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The images of the checks on a real cluster, with the chart's own Role: a check cannot find the login that its pod
 * names, and a real kubelet's answer for an image that is not there ends the verify. No registry with a password runs
 * here, so a pull that needs the login is not proven.
 */
@Tag("kind")
class VerifyPullSecretIT {
    private static final PublicationKey BINDING = new PublicationKey("c".repeat(64));
    private static final String SECRET = "TEST-kind-pull-value";
    private static final RegistryCredential LOGIN =
            new RegistryCredential("registry.example.invalid", "TEST-user", SECRET);
    /** No registry answers for this name. */
    private static final String ABSENT_IMAGE = "registry.example.invalid/test-check:TEST";
    /**
     * The value is written in two parts, so that only the control file and a real leak have it whole. Each search prints
     * what it found. The kubelet keeps a Secret volume in memory, and a check has one such mount of its own, its /tmp.
     * The name of the Secret is not in the list of mounts, but the names of the namespace and of a claim can be there.
     */
    private static final String SEARCH = "S=TEST-kind-; S=${S}pull-value; echo $S > /tmp/control; "
            + "env | grep $S; "
            + "grep ' - tmpfs ' /proc/self/mountinfo | cut -d ' ' -f 5 | grep -v -E '^/(dev|proc|sys)(/|$)|^/tmp$'; "
            + "find / \\( -path /proc -o -path /sys -o -path /dev \\) -prune -o -type f -print0 2>/dev/null"
            + " | xargs -0 grep -ls $S; find / -name '*dockerconfigjson*' 2>/dev/null; true";

    private static final String OF_THE_ACCOUNT = "test-of-the-account";

    private final UUID attempt = UUID.randomUUID();
    private final String runId = ClusterUnits.runId();
    private String namespace;
    private KubernetesClient worker;
    private KubernetesRunRuntime runtime;

    @BeforeEach
    void aWorkerWithTheChartsRole() {
        namespace = KindCluster.newNamespace("test-verify-pull");
        worker = ChartRoleIT.impersonatingTheChartRole(namespace);
        runtime = new KubernetesRunRuntime(worker, ClusterUnits.config(namespace),
                new RegistryImageReader(HttpClient.newHttpClient(), null));
    }

    @AfterEach
    void removeTheNamespace() {
        worker.close();
        ClusterUnits.deleteNamespace(namespace);
    }

    private RunHandle builtAndParked() {
        List<String> lines = new ArrayList<>();
        RunHandle handle = runtime.createHeld(ClusterUnits.held(runId, "echo TEST-work > /handoff/work"), BINDING);
        assertTrue(runtime.salvage(handle).salvaged());
        assertEquals(PublishEnd.ended(), runtime.publish(handle, lines::add), lines.toString());
        runtime.park(handle);
        return handle;
    }

    private ContainerSpec check(String image, String command) {
        return new ContainerSpec(image, List.of(command), Map.of(),
                List.of(Mount.writable(VerifyUnitSpec.VOLUME_PREFIX + attempt, VerifyUnitSpec.WORKSPACE_PATH)),
                ClusterUnits.SHELL);
    }

    private VerifyUnitSpec spec(ContainerSpec... checks) {
        ContainerSpec prepare = new ContainerSpec(KindCluster.UNIT_IMAGE, List.of("spire-verify-prepare"),
                Map.of("TEST_CLONE", "TEST-clone-credential"),
                List.of(Mount.readOnly(VerifyUnitSpec.HANDOFF, "/handoff"),
                        Mount.writable(VerifyUnitSpec.VOLUME_PREFIX + attempt, VerifyUnitSpec.WORKSPACE_PATH)));
        return new VerifyUnitSpec(runId, attempt, prepare, List.of(checks), EnterpriseEnvironment.NONE, 256L << 20,
                500_000_000L, 256L << 20, Duration.ofMinutes(8)).withPull(new ImagePull(LOGIN, Set.of(ABSENT_IMAGE)));
    }

    /** Read as the cluster's administrator: the worker's Role may not read a Secret. */
    private boolean isPullSecretThere() {
        return KindCluster.client().secrets().inNamespace(namespace)
                .withName(VerifyNames.pullSecret(runId, attempt)).get() != null;
    }

    @Test
    void aCheckSeesNoLoginInItsEnvironmentFilesOrMounts() {
        RunHandle handle = builtAndParked();

        VerifyRun run = runtime.verifyHeld(handle, BINDING, spec(check(KindCluster.UNIT_IMAGE, SEARCH)), () -> true);

        assertEquals(0, run.checks().getFirst().exitCode(), run.checks().toString());
        assertEquals(List.of("/tmp/control"), run.checks().getFirst().tail(),
                "what has the login: a variable, a mount in memory, or a file");
        assertTrue(isPullSecretThere(), "the case this test is for");
        runtime.removeVerify(handle, attempt);
        assertFalse(isPullSecretThere());
        runtime.destroyHeld(handle, BINDING);
    }

    /** As on a cluster where the deployment's own images need a login. The units run on this account. */
    private void theServiceAccountHasAPullSecret() {
        KubernetesClient admin = KindCluster.client();
        // The cluster makes this account a moment after the namespace.
        admin.serviceAccounts().inNamespace(namespace).withName("default")
                .waitUntilCondition(account -> account != null, 60, TimeUnit.SECONDS);
        admin.serviceAccounts().inNamespace(namespace).withName("default").edit((ServiceAccount account) ->
                new ServiceAccountBuilder(account).addNewImagePullSecret(OF_THE_ACCOUNT).build());
    }

    @Test
    void theChecksPodNamesTheLoginsOfItsServiceAccountAndItsOwnGoesWithTheClaim() {
        theServiceAccountHasAPullSecret();
        RunHandle handle = builtAndParked();

        VerifyRun run = runtime.verifyHeld(handle, BINDING, spec(check(KindCluster.UNIT_IMAGE, "true")), () -> true);

        assertEquals(0, run.checks().getFirst().exitCode(), run.checks().toString());
        String checks = VerifyNames.checksPod(runId, attempt);
        Pod pod = ClusterUnits.pod(namespace, checks);
        assertEquals(Set.of(OF_THE_ACCOUNT, VerifyNames.pullSecret(runId, attempt)), pod.getSpec().getImagePullSecrets().stream()
                .map(LocalObjectReference::getName).collect(Collectors.toSet()));

        // What a run worker of an older version does with the attempt: it does not know the Secret.
        KubernetesClient admin = KindCluster.client();
        assertTrue(isPullSecretThere(), "the case this test is for");
        admin.pods().inNamespace(namespace).withName(checks).delete();
        admin.persistentVolumeClaims().inNamespace(namespace).withName(VerifyNames.claim(runId, attempt)).delete();
        admin.secrets().inNamespace(namespace).withName(VerifyNames.pullSecret(runId, attempt))
                .waitUntilCondition(secret -> secret == null, 120, TimeUnit.SECONDS);
        runtime.destroyHeld(handle, BINDING);
    }

    @Test
    void anImageThatNoRegistryHasEndsTheVerifyAndKeepsTheResultBeforeIt() {
        RunHandle handle = builtAndParked();

        VerifyRun run = runtime.verifyHeld(handle, BINDING,
                spec(check(KindCluster.UNIT_IMAGE, "echo TEST-first"), check(ABSENT_IMAGE, "true")), () -> true);

        assertTrue(run.imageUnavailable(), run.toString());
        assertEquals(2, run.checks().size());
        assertEquals(List.of("TEST-first"), run.checks().get(0).tail());
        assertNull(run.checks().get(1).exitCode());
        runtime.removeVerify(handle, attempt);
        assertFalse(isPullSecretThere());
        runtime.destroyHeld(handle, BINDING);
    }
}
