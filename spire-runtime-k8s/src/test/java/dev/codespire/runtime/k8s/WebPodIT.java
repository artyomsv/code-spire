package dev.codespire.runtime.k8s;

import dev.codespire.runtime.EgressAttempt;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.LogChannel;
import dev.codespire.runtime.RunHandle;
import io.fabric8.kubernetes.api.model.NamespaceBuilder;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.api.model.ServiceBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What an agent can open through its web pod on a cluster that enforces policies, with the chart's Role. The site is a
 * pod of this cluster, so its address is private: a list reaches it because the deployment allows the block, as it would
 * an internal package registry's, and OPEN does not.
 */
@Tag("kind")
class WebPodIT {

    private static final String SITE = "test-site";

    private static final String ANSWER = "TEST-site-answer";

    private String namespace;

    private String siteNamespace;

    private KubernetesClient worker;

    private String siteAddress;

    @BeforeEach
    void aSiteAndAWorkerWithTheChartsRole() {
        namespace = KindCluster.newNamespace("test-web");
        worker = ChartRoleIT.impersonatingTheChartRole(namespace);
        siteNamespace = "test-site-" + UUID.randomUUID().toString().substring(0, 8);
        KindCluster.client().namespaces().resource(new NamespaceBuilder().withNewMetadata().withName(siteNamespace)
                .addToLabels("spire-test", "TEST").endMetadata().build()).create();
        Pod site = new PodBuilder()
                .withNewMetadata().withName(SITE).withNamespace(siteNamespace).addToLabels("app", SITE).endMetadata()
                .withNewSpec().withRestartPolicy("Always")
                .withNewSecurityContext().addNewSysctl("net.ipv4.ip_unprivileged_port_start", "0").endSecurityContext()
                .addNewContainer().withName("site").withImage(KindCluster.UNIT_IMAGE).withImagePullPolicy("IfNotPresent")
                .withCommand("/bin/sh", "-c", "nc -ll -p 80 -e /usr/local/bin/spire-test-site").endContainer().endSpec().build();
        KindCluster.client().pods().inNamespace(siteNamespace).resource(site).create();
        KindCluster.client().services().inNamespace(siteNamespace).resource(new ServiceBuilder()
                .withNewMetadata().withName(SITE).withNamespace(siteNamespace).endMetadata()
                .withNewSpec().withClusterIP("None").withSelector(Map.of("app", SITE)).addNewPort().withPort(80).endPort()
                .endSpec().build()).create();
        siteAddress = KindCluster.client().pods().inNamespace(siteNamespace).withName(SITE).waitUntilCondition(
                pod -> pod != null && pod.getStatus() != null && pod.getStatus().getPodIP() != null
                        && "Running".equals(pod.getStatus().getPhase()), 120, TimeUnit.SECONDS).getStatus().getPodIP();
    }

    @AfterEach
    void removeTheNamespaces() {
        worker.close();
        ClusterUnits.deleteNamespace(namespace);
        ClusterUnits.deleteNamespace(siteNamespace);
    }

    private String siteHost() {
        return SITE + "." + siteNamespace + ".svc.cluster.local";
    }

    private KubernetesRunRuntime runtime() {
        return new KubernetesRunRuntime(worker, ClusterUnits.config(namespace)
                .withAgentAllowedCidrs(List.of(siteAddress + "/32")), new RegistryImageReader(HttpClient.newHttpClient(), null));
    }

    /**
     * Cilium never matches a pod of its own cluster by address, so this stand-in for an internal registry stays closed
     * there even when its block is allowed (deploy/README.md says so). A registry outside the cluster is matched.
     */
    private static boolean matchesPodsByAddress() {
        return KindCluster.client().apps().daemonSets().inNamespace("kube-system").withName("cilium").get() == null;
    }

    /** Asks for the site by name, for a second name, for the site's address without the proxy, and for the API server. */
    private String agentScript() {
        String api = KindRuntime.apiAddress();
        return "exec 2>/dev/null; site=no; for i in $(seq 1 5); do wget -q -T 4 -O - http://" + siteHost() + "/ | grep -q " + ANSWER
                + " && site=yes && break; sleep 1; done; echo TEST-site $site; "
                + "wget -q -T 8 -O /dev/null http://other.example.test/ && echo TEST-other yes || echo TEST-other no; "
                + "nc -w 4 " + siteAddress + " 80 </dev/null && echo TEST-direct yes || echo TEST-direct no; "
                + "printf 'CONNECT " + api + " HTTP/1.0\\r\\n\\r\\n' | nc -w 8 spire-web 8891 | head -1 | grep -q ' 200 '"
                + " && echo TEST-api yes || echo TEST-api no";
    }

    private List<String> linesUnder(EgressPolicy web, List<EgressAttempt> record) {
        KubernetesRunRuntime runtime = runtime();
        RunHandle handle = runtime.create(ClusterUnits.pushing(ClusterUnits.runId(), agentScript()).withWeb(web));
        List<String> lines = ClusterUnits.attach(runtime, handle, LogChannel.AGENT);
        assertTrue(runtime.salvage(handle).salvaged());
        record.addAll(runtime.egressOf(handle));
        runtime.destroy(handle);
        assertEquals(List.of(), runtime.discoverUnits());
        return lines;
    }

    @Test
    void aListedSiteIsReachedByNameAndNothingElseIs() {
        List<EgressAttempt> record = new ArrayList<>();
        boolean reached = matchesPodsByAddress();

        List<String> lines = linesUnder(new EgressPolicy(EgressPolicy.Mode.ENFORCE, Set.of(siteHost())), record);

        assertEquals(List.of("TEST-site " + (reached ? "yes" : "no"), "TEST-other no", "TEST-direct no", "TEST-api no"), lines, record.toString());
        assertTrue(record.contains(new EgressAttempt(siteHost(), 80, true, !reached, EgressAttempt.Source.WEB)), record.toString());
        assertTrue(record.contains(new EgressAttempt("other.example.test", 80, false).from(EgressAttempt.Source.WEB)),
                record.toString());
    }

    /** The proxy refuses nothing under OPEN, so only the policy keeps the private network and the API server out. */
    @Test
    void openReachesNoPrivateAddress() {
        List<EgressAttempt> record = new ArrayList<>();

        List<String> lines = linesUnder(new EgressPolicy(EgressPolicy.Mode.REPORT, Set.of()), record);

        assertEquals(List.of("TEST-site no", "TEST-other no", "TEST-direct no", "TEST-api no"), lines, record.toString());
        EgressAttempt site = record.stream().filter(attempt -> attempt.host().equals(siteHost())).findFirst().orElseThrow();
        assertTrue(site.allowed() && site.unreached(), record.toString());
        assertFalse(record.stream().anyMatch(attempt -> !attempt.allowed()), record.toString());
    }
}
