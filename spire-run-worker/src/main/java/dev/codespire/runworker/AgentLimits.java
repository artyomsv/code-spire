package dev.codespire.runworker;

import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * The memory, the CPUs and the number of threads of one agent, and of the check commands that take its place in the
 * slot. One set for every run of this worker: a Java build needs more than the default, and a repository cannot ask for more than the operator
 * gives (artyomsv/code-spire#634).
 *
 * <p>The defaults are repeated in the chart's {@code files/unit-sizes.yaml} (ChartAgentLimitsTest); the chart passes
 * {@code runWorker.runs.limits} here and checks the run namespace's quota against it.
 */
@ApplicationScoped
public class AgentLimits {

    /** Under this no harness runs beside its own {@code /tmp}, which is charged to the same memory. */
    static final int MIN_MEMORY_MIB = 1024;

    static final int MIN_CPU_MILLIS = 500;

    /** What every container had before a Java build needed more. */
    static final int MIN_TASKS = 512;

    @ConfigProperty(name = "spire.run.agent-memory-mib")
    int memoryMib = 4096;

    @ConfigProperty(name = "spire.run.agent-cpu-millis")
    int cpuMillis = 2000;

    /** Docker only: a cluster limits the processes of a pod itself. */
    @ConfigProperty(name = "spire.run.agent-max-tasks")
    int maxTasks = 4096;

    /** Refused at startup: a run that is killed for memory minutes later names nothing. */
    void onStart(@Observes StartupEvent event) {
        requireUsable();
    }

    void requireUsable() {
        if (memoryMib < MIN_MEMORY_MIB) {
            throw new IllegalStateException("SPIRE_RUN_AGENT_MEMORY_MIB (spire.run.agent-memory-mib) is " + memoryMib
                    + "; it must be at least " + MIN_MEMORY_MIB + ".");
        }
        if (cpuMillis < MIN_CPU_MILLIS) {
            throw new IllegalStateException("SPIRE_RUN_AGENT_CPU_MILLIS (spire.run.agent-cpu-millis) is " + cpuMillis
                    + "; it must be at least " + MIN_CPU_MILLIS + ".");
        }
    }

    long memoryBytes() {
        return memoryMib * 1024L * 1024;
    }

    long nanoCpus() {
        return cpuMillis * 1_000_000L;
    }

    /**
     * Refused here and not at every startup: only the Docker arm asks for it, and a number that Kubernetes never uses must
     * not stop a worker there. Read it here and not from the field: another bean holds a proxy of this one, whose fields
     * keep the defaults.
     */
    long taskLimit() {
        if (maxTasks < MIN_TASKS) {
            throw new IllegalStateException("SPIRE_RUN_AGENT_MAX_TASKS (spire.run.agent-max-tasks) is " + maxTasks
                    + "; it must be at least " + MIN_TASKS + ".");
        }
        return maxTasks;
    }
}
