package dev.codespire.runtime.k8s;

import dev.codespire.runtime.LogChannel;
import dev.codespire.runtime.RunHandle;
import io.fabric8.kubernetes.api.model.ServiceAccountBuilder;
import io.fabric8.kubernetes.api.model.rbac.Role;
import io.fabric8.kubernetes.api.model.rbac.RoleBindingBuilder;
import io.fabric8.kubernetes.client.Config;
import io.fabric8.kubernetes.client.ConfigBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientBuilder;
import io.fabric8.kubernetes.client.KubernetesClientException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The arm with exactly the verbs the chart grants the run worker, and no more. The Role's rules are read from the
 * chart's own template, so the chart is the one definition: a verb the arm needs and the chart lacks fails here. The
 * arm's client impersonates a ServiceAccount bound to that Role; the kind admin may impersonate.
 */
@Tag("kind")
class ChartRoleIT {

    /** The Gradle test task runs in the module's directory. */
    private static final Path CHART_ROLE = Path.of("..", "deploy", "helm", "spire", "templates",
            "run-worker-rbac.yaml");

    private static final String ACCOUNT = "test-run-worker";

    private String namespace;

    private KubernetesClient impersonating;

    @AfterEach
    void removeTheNamespace() {
        if (impersonating != null) {
            impersonating.close();
        }
        ClusterUnits.deleteNamespace(namespace);
    }

    @Test
    void createAttachAndDestroyNeedNoVerbTheChartDoesNotGrant() {
        namespace = KindCluster.newNamespace("test-rbac");
        impersonating = impersonatingTheChartRole(namespace);
        // Proves the impersonation took: the admin may list Secrets, the run worker may not.
        KubernetesClientException forbidden = assertThrows(KubernetesClientException.class,
                () -> impersonating.secrets().inNamespace(namespace).list());
        assertEquals(403, forbidden.getCode());

        KubernetesRunRuntime runtime = new KubernetesRunRuntime(impersonating, ClusterUnits.config(namespace),
                new RegistryImageReader(HttpClient.newHttpClient(), null));
        String runId = ClusterUnits.runId();
        RunHandle handle = runtime.create(ClusterUnits.unit(runId, "echo TEST-agent-line"));
        List<String> lines = ClusterUnits.attach(runtime, handle, LogChannel.AGENT);
        assertTrue(lines.contains("TEST-agent-line"), lines.toString());
        assertEquals(List.of(handle), runtime.discoverUnits());
        runtime.cancel(handle);
        runtime.destroy(handle);

        assertEquals(List.of(), runtime.discoverUnits());
    }

    /**
     * A client that acts as a ServiceAccount of {@code namespace} bound to the chart's Role there, and holds no other
     * grant. The caller closes it.
     */
    static KubernetesClient impersonatingTheChartRole(String namespace) {
        bindTheChartRole(namespace);
        return asTheBoundAccount(namespace);
    }

    /** One more client of the account that {@link #impersonatingTheChartRole} has bound. The caller closes it. */
    static KubernetesClient asTheBoundAccount(String namespace) {
        return new KubernetesClientBuilder().withConfig(new ConfigBuilder(Config.autoConfigure(null))
                .withImpersonateUsername("system:serviceaccount:" + namespace + ":" + ACCOUNT).build()).build();
    }

    private static void bindTheChartRole(String namespace) {
        KubernetesClient admin = KindCluster.client();
        admin.serviceAccounts().inNamespace(namespace).resource(new ServiceAccountBuilder()
                .withNewMetadata().withName(ACCOUNT).withNamespace(namespace).endMetadata().build()).create();
        Role role = chartRole();
        role.getMetadata().setNamespace(namespace);
        admin.rbac().roles().inNamespace(namespace).resource(role).create();
        admin.rbac().roleBindings().inNamespace(namespace).resource(new RoleBindingBuilder()
                .withNewMetadata().withName(ACCOUNT).withNamespace(namespace).endMetadata()
                .withNewRoleRef().withApiGroup("rbac.authorization.k8s.io").withKind("Role")
                .withName(role.getMetadata().getName()).endRoleRef()
                .addNewSubject().withKind("ServiceAccount").withName(ACCOUNT).withNamespace(namespace).endSubject()
                .build()).create();
    }

    /**
     * The template's {@code rules:} block, which holds no template expression, under a plain Role header. Asserted
     * non-empty, so a moved block cannot turn this into a test of no rules at all.
     */
    static Role chartRole() {
        String template;
        try {
            template = Files.readString(CHART_ROLE);
        } catch (IOException e) {
            throw new IllegalStateException("cannot read the chart's run worker Role at " + CHART_ROLE.toAbsolutePath(),
                    e);
        }
        int rules = template.indexOf("\nrules:\n");
        int end = template.indexOf("\n---", rules);
        if (rules < 0 || end < 0) {
            throw new IllegalStateException("no rules: block followed by --- in " + CHART_ROLE);
        }
        String block = template.substring(rules + 1, end);
        if (block.contains("{{")) {
            throw new IllegalStateException("the Role's rules hold a template expression; render it here: " + block);
        }
        String yaml = "apiVersion: rbac.authorization.k8s.io/v1\nkind: Role\nmetadata:\n  name: " + ACCOUNT + "\n"
                + block + "\n";
        Role role = KindCluster.client().getKubernetesSerialization().unmarshal(yaml, Role.class);
        if (role.getRules() == null || role.getRules().size() < 5) {
            throw new IllegalStateException("read too few rules from " + CHART_ROLE + ": " + role.getRules());
        }
        return role;
    }
}
