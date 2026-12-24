package dev.codespire.runworker;

import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * The memory and the CPUs of one agent, and of the check commands that take its place in the slot. One pair for every
 * run of this worker: a Java build needs more than the default, and a repository cannot ask for more than the operator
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

    @ConfigProperty(name = "spire.run.agent-memory-mib")
    int memoryMib = 4096;

    @ConfigProperty(name = "spire.run.agent-cpu-millis")
    int cpuMillis = 2000;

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
}
