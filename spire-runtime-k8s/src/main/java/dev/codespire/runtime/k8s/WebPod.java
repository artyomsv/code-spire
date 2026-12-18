package dev.codespire.runtime.k8s;

import dev.codespire.runtime.RunUnitSpec;
import io.fabric8.kubernetes.api.model.Container;
import io.fabric8.kubernetes.api.model.ContainerBuilder;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.api.model.Quantity;

/**
 * Pod W of a unit: the agent's way to the hosts an administrator opened for its repository. It exists only for a unit
 * with {@link RunUnitSpec#web()}. It holds no credential, and it is a pod of its own so that traffic a steered agent
 * chooses never meets the pod that holds the model credential. Its filter is by host name; its network policy keeps
 * private addresses out whatever a name resolves to.
 */
final class WebPod {

    static final String WEB_PROXY = "web-proxy";

    private static final String TMP_VOLUME = "tmp-web";
    private static final Quantity TMP_SIZE = new Quantity("16Mi");
    private static final long TERMINATION_GRACE_SECONDS = 30;
    private static final int STARTUP_PERIOD_SECONDS = 1;
    private static final int STARTUP_FAILURES = 20;

    private WebPod() {
    }

    /** On the proxy pod's node, as the unit pod is: the agent speaks plain HTTP to it. */
    static Pod of(UnitContext unit) {
        KubernetesRuntimeConfig config = unit.config();
        return new PodBuilder()
                .withMetadata(PodSupport.metadata(UnitNames.webPod(unit.runId()), UnitPolicies.WEB_ROLE, unit))
                .withNewSpec()
                .withRestartPolicy("Never")
                .withAutomountServiceAccountToken(false)
                .withEnableServiceLinks(false)
                .withShareProcessNamespace(false)
                .withSecurityContext(PodSupport.podSecurity())
                .withActiveDeadlineSeconds(ProxyPod.deadlineSeconds(unit.spec(), config))
                .withTerminationGracePeriodSeconds(TERMINATION_GRACE_SECONDS)
                .withAffinity(UnitPod.onTheProxyPodsNode(unit.runId()))
                .withInitContainers(ProxyPod.seal(config))
                .withContainers(webProxy(unit))
                .withVolumes(PodSupport.memoryEmptyDir(TMP_VOLUME, TMP_SIZE))
                .endSpec()
                .build();
    }

    private static Container webProxy(UnitContext unit) {
        ContainerBuilder builder = new ContainerBuilder()
                .withName(WEB_PROXY)
                .withImage(PodSupport.pinned(unit.config().egressImage()))
                .withResources(ContainerResources.smallProxy())
                .withSecurityContext(PodSupport.restrictedReadOnly())
                .withStartupProbe(PodSupport.tcpStartup(RunUnitSpec.WEB_PROXY_PORT, STARTUP_PERIOD_SECONDS, STARTUP_FAILURES))
                .addToVolumeMounts(PodSupport.writableMount(TMP_VOLUME, PodSupport.TMP_PATH));
        PodSupport.withEnvironmentSecret(builder, UnitNames.environmentSecret(unit.runId(), UnitNames.WEB_SECRET));
        return PodSupport.listening(builder, RunUnitSpec.WEB_PROXY_PORT).build();
    }
}
