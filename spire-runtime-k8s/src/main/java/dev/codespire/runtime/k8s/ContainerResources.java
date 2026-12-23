package dev.codespire.runtime.k8s;

import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.SignInUnitSpec;
import dev.codespire.runtime.VerifyUnitSpec;
import io.fabric8.kubernetes.api.model.Quantity;
import io.fabric8.kubernetes.api.model.ResourceRequirements;
import io.fabric8.kubernetes.api.model.ResourceRequirementsBuilder;

/**
 * Requests and limits of every container of a unit, from the spec's "Resources" table. A container with no
 * request or limit is a defect: the scheduler cannot place it and one runaway process can starve its node.
 *
 * <p>The chart counts its quota with the sums of these sizes, in {@code deploy/helm/spire/files/unit-sizes.yaml}: a
 * changed size changes that file too ({@code ChartUnitSizesTest}).
 */
final class ContainerResources {

    private static final long NANO_CPUS_PER_MILLICORE = 1_000_000L;

    private ContainerResources() {
    }

    /** The seal and the fetch-closed check, each a JVM start. */
    static ResourceRequirements seal() {
        return of(new Sizes("50m", "64Mi"), new Sizes("500m", "256Mi"));
    }

    static ResourceRequirements fetch() {
        return of(new Sizes("250m", "256Mi"), new Sizes("2", "1Gi"));
    }

    static ResourceRequirements publisher() {
        return of(new Sizes("50m", "128Mi"), new Sizes("500m", "512Mi"));
    }

    /** A publisher that clones, gates and pushes in a pod of its own, after the agent: more than a sidecar that waits. */
    static ResourceRequirements pushingPublisher() {
        return of(new Sizes("100m", "256Mi"), new Sizes("1", "2Gi"));
    }

    /**
     * The agent's limits are the spec's; its requests are the deployment's, clamped to the limits because the API
     * server refuses a pod whose request exceeds its limit. A limit below one millicore rounds up to one.
     */
    static ResourceRequirements agent(RunUnitSpec spec, KubernetesRuntimeConfig config) {
        return limitedTo(new Limits(spec.nanoCpus(), spec.memoryBytes()), config);
    }

    /** The sign-in container: the spec's limits, and the agent's requests clamped to them. */
    static ResourceRequirements signIn(SignInUnitSpec spec, KubernetesRuntimeConfig config) {
        return limitedTo(new Limits(spec.nanoCpus(), spec.memoryBytes()), config);
    }

    /** One check of a verify: the verify spec's limits, and the agent's requests clamped to them. */
    static ResourceRequirements check(VerifyUnitSpec spec, KubernetesRuntimeConfig config) {
        return limitedTo(new Limits(spec.nanoCpus(), spec.memoryBytes()), config);
    }

    /** A container's CPU (in nanocores) and memory (in bytes) limits, as a spec states them. */
    private record Limits(long nanoCpus, long memoryBytes) {
    }

    private static ResourceRequirements limitedTo(Limits limits, KubernetesRuntimeConfig config) {
        long millicores = Math.max(1, (limits.nanoCpus() + NANO_CPUS_PER_MILLICORE - 1) / NANO_CPUS_PER_MILLICORE);
        Quantity cpuLimit = new Quantity(millicores + "m");
        Quantity memoryLimit = new Quantity(String.valueOf(limits.memoryBytes()));
        Quantity cpuRequest = smaller(new Quantity(config.agentRequestCpu()), cpuLimit);
        Quantity memoryRequest = smaller(new Quantity(config.agentRequestMemory()), memoryLimit);
        return of(new Sizes(cpuRequest.toString(), memoryRequest.toString()),
                new Sizes(cpuLimit.toString(), memoryLimit.toString()));
    }

    private static Quantity smaller(Quantity request, Quantity limit) {
        boolean requestFits = Quantity.getAmountInBytes(request).compareTo(Quantity.getAmountInBytes(limit)) <= 0;
        return requestFits ? request : limit;
    }

    static ResourceRequirements modelProxy() {
        return of(new Sizes("50m", "128Mi"), new Sizes("500m", "192Mi"));
    }

    /** The egress proxy and the fetch proxy. */
    static ResourceRequirements smallProxy() {
        return of(new Sizes("25m", "16Mi"), new Sizes("500m", "64Mi"));
    }

    /** A CPU and a memory quantity, as Kubernetes writes them ("250m", "256Mi"). */
    private record Sizes(String cpu, String memory) {
    }

    private static ResourceRequirements of(Sizes request, Sizes limit) {
        return new ResourceRequirementsBuilder()
                .addToRequests("cpu", new Quantity(request.cpu()))
                .addToRequests("memory", new Quantity(request.memory()))
                .addToLimits("cpu", new Quantity(limit.cpu()))
                .addToLimits("memory", new Quantity(limit.memory()))
                .build();
    }
}
