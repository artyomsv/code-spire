package dev.codespire.runworker;

import dev.codespire.contract.store.HostPlace;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunRuntime;
import io.quarkus.runtime.StartupEvent;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import java.util.Optional;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

/**
 * The host on which this worker makes its units, as the rows name it (artyomsv/code-spire#680). Two workers with one name see
 * the same units, and a worker of another name sees none of them.
 */
@ApplicationScoped
public class RunHost {

    static final String VARIABLE = "SPIRE_RUN_HOST_ID";

    private static final Logger LOG = Logger.getLogger(RunHost.class);

    @Inject
    RunRuntime runtime;

    @Inject
    WorkerRuntimes runtimes;

    @Inject
    BuildLane buildLane;

    /** Replaces the measured name. The arm stays in front of it. */
    @ConfigProperty(name = "spire.run.host-id")
    Optional<String> setting;

    private volatile String id;

    private volatile String daemon;

    /** Before the messaging channels start: without a name every row of a build would be wrong. */
    void check(@Observes @Priority(WorkerDrain.BEFORE_THE_CHANNELS) StartupEvent event) {
        Optional<String> measured = runtimes.hostId(runtime);
        id = named(measured);
        daemon = measured.orElse(null);
        LOG.infof("this worker makes its run units on the host %s", id);
        if (daemon == null && armOfDropped() != null) {
            LOG.warnf("the runtime of %s did not say who it is; never run a second worker on it with another name", id);
        }
    }

    private String named(Optional<String> measured) {
        String name = setting.map(String::strip).filter(text -> !text.isEmpty()).or(() -> measured)
                .orElseThrow(() -> new IllegalStateException("The runtime of this worker (" + arm() + ") did not name its host."
                        + " A log line before this one says why. If the runtime was down or slow, start the worker again when it"
                        + " answers. Only when it can never give a fixed id, set " + VARIABLE + " to a name of this host that no"
                        + " other host has."));
        String host = HostPlace.host(arm(), name);
        if (!HostPlace.isValid(host)) {
            // Without the name: a value that was put here by mistake can be a secret.
            throw new IllegalStateException("The name of this host cannot be used. Set " + VARIABLE + " to 1 to 128 letters,"
                    + " digits, colons, dots, underscores or hyphens, with a letter or a digit first.");
        }
        return host;
    }

    String arm() {
        return runtime.type().name();
    }

    String id() {
        if (id == null) {
            throw new IllegalStateException("The host of this worker was asked for before the worker had started");
        }
        return id;
    }

    /** Which hosts can read a finished build of this one, as the orchestrator is told it. */
    String placeOf(boolean isStored) {
        String arm = armOfDropped();
        return isStored && arm != null ? HostPlace.anyOf(arm) : id();
    }

    /**
     * What the runtime calls itself, whatever the setting says: two workers with two names can be on one Docker daemon. Asked once,
     * at the start. Null when it did not say it, and then only the name tells hosts apart.
     */
    String daemon() {
        return daemon;
    }

    /** False until the start named it. */
    boolean isNamed() {
        return id != null;
    }

    boolean takesBuilds() {
        return buildLane.isOn();
    }

    /** The arm whose builds leave nothing on their host once their disk was dropped. Null when the unit stays there. */
    String armOfDropped() {
        return runtime instanceof PublicationRuntime publication && !publication.unitOutlivesItsWork() ? arm() : null;
    }
}
