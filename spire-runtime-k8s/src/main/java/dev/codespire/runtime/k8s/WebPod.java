package dev.codespire.runtime.k8s;

import dev.codespire.runtime.RunUnitSpec;
import io.fabric8.kubernetes.api.model.Affinity;
import io.fabric8.kubernetes.api.model.Container;
import io.fabric8.kubernetes.api.model.ContainerBuilder;
import io.fabric8.kubernetes.api.model.ObjectMeta;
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

    /**
     * What a web pod takes from its owner, a unit or a verify attempt.
     *
     * @param secret the name of the Secret that is the proxy's configuration
     */
    record Shape(ObjectMeta metadata, String secret, long deadlineSeconds, Affinity affinity) {
    }

    /** On the proxy pod's node, as the unit pod is: the agent speaks plain HTTP to it. */
    static Pod of(UnitContext unit) {
        String runId = unit.runId();
        return of(new Shape(PodSupport.metadata(UnitNames.webPod(runId), UnitPolicies.WEB_ROLE, unit),
                UnitNames.environmentSecret(runId, UnitNames.WEB_SECRET),
                ProxyPod.deadlineSeconds(unit.spec(), unit.config()), UnitPod.onTheProxyPodsNode(runId)), unit.config());
    }

    static Pod of(Shape shape, KubernetesRuntimeConfig config) {
        return new PodBuilder()
                .withMetadata(shape.metadata())
                .withNewSpec()
                .withRestartPolicy("Never")
                .withAutomountServiceAccountToken(false)
                .withEnableServiceLinks(false)
                .withShareProcessNamespace(false)
                .withSecurityContext(PodSupport.podSecurity())
                .withActiveDeadlineSeconds(shape.deadlineSeconds())
                .withTerminationGracePeriodSeconds(TERMINATION_GRACE_SECONDS)
                .withAffinity(shape.affinity())
                .withInitContainers(ProxyPod.seal(config))
                .withContainers(webProxy(shape.secret(), config))
                .withVolumes(PodSupport.memoryEmptyDir(TMP_VOLUME, TMP_SIZE))
                .endSpec()
                .build();
    }

    private static Container webProxy(String secret, KubernetesRuntimeConfig config) {
        ContainerBuilder builder = new ContainerBuilder()
                .withName(WEB_PROXY)
                .withImage(PodSupport.pinned(config.egressImage()))
                .withResources(ContainerResources.smallProxy())
                .withSecurityContext(PodSupport.restrictedReadOnly())
                .withStartupProbe(PodSupport.tcpStartup(RunUnitSpec.WEB_PROXY_PORT, STARTUP_PERIOD_SECONDS, STARTUP_FAILURES))
                .addToVolumeMounts(PodSupport.writableMount(TMP_VOLUME, PodSupport.TMP_PATH));
        PodSupport.withEnvironmentSecret(builder, secret);
        return PodSupport.listening(builder, RunUnitSpec.WEB_PROXY_PORT).build();
    }
}
