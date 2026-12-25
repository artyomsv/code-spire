package dev.codespire.runtime.docker;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.exception.NotModifiedException;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Which containers of a unit a cancel stops, whether one is alive, and the kill itself. */
final class ContainerKill {

    /**
     * The JDK's own logger, not a framework one.
     *
     * <p>This module is Apache-2.0 and carries exactly two dependencies — the runtime SPI and the
     * Docker client. Pulling a logging framework in for one warning would widen that for every
     * consumer of a reference adapter, and {@code System.Logger} routes into whichever backend the
     * host service already has.
     */
    private static final System.Logger LOG = System.getLogger(ContainerKill.class.getName());

    /** The roles a cancel stops after the agent and the publisher. */
    private static final Set<String> BESIDE_THE_BUILD = Set.of(DockerRunRuntime.DELIVERY, DockerRunRuntime.VERIFY,
            DockerRunNetworks.PROXY, ModelProxyContainer.ROLE, DockerRunNetworks.WEB, DockerKeptWork.UPLOAD);

    /** The daemon's words for a container whose process exists. */
    private static final Set<String> LIVE_STATES = Set.of("running", "paused", "restarting");

    private final Consumer<String> kill;

    private final Predicate<String> isRunning;

    ContainerKill(DockerClient client) {
        this(id -> client.killContainerCmd(id).exec(),
                id -> !Boolean.FALSE.equals(client.inspectContainerCmd(id).exec().getState().getRunning()));
    }

    /** @param isRunning asks the daemon about one container; true when it does not say */
    ContainerKill(Consumer<String> kill, Predicate<String> isRunning) {
        this.kill = kill;
        this.isRunning = isRunning;
    }

    static boolean isBesideTheBuild(String role) {
        return role != null && BESIDE_THE_BUILD.contains(role);
    }

    /** Of the unit's containers, only one that a cancel would stop counts; an ended one stays listed as {@code exited}. */
    static boolean isLiveAndStoppable(String role, String state) {
        boolean isStoppable = DockerRunRuntime.AGENT.equals(role) || DockerRunRuntime.PUBLISHER.equals(role)
                || isBesideTheBuild(role);
        return isStoppable && state != null && LIVE_STATES.contains(state);
    }

    /**
     * Kill a container that may already be gone.
     *
     * <p>Quiet about the expected cases ONLY: a swallowed refusal once left a live agent running with no log line, after
     * the caller had decided that the run was over. Gone and already stopped are the outcome this call wanted. The daemon
     * answers a kill of an ended container with a conflict instead, so after any other refusal the container itself is
     * asked. Anything else is said out loud without changing the outcome: a best-effort kill that throws would lose the
     * terminal result and leave the run 'running' forever.
     */
    void quietly(String containerId) {
        try {
            kill.accept(containerId);
        } catch (NotFoundException | NotModifiedException expected) {
            // Gone, or already stopped. Both are the outcome this call wanted.
        } catch (RuntimeException e) {
            if (isKnownToHaveEnded(containerId)) {
                return;
            }
            LOG.log(System.Logger.Level.WARNING,
                    "container " + containerId + " could not be killed (" + e.getClass().getSimpleName()
                            + "); it may still be running", e);
        }
    }

    /** False when the daemon does not say: a container nobody could look at may still be running. */
    private boolean isKnownToHaveEnded(String containerId) {
        try {
            return !isRunning.test(containerId);
        } catch (NotFoundException gone) {
            return true;
        } catch (RuntimeException unreadable) {
            return false;
        }
    }
}
