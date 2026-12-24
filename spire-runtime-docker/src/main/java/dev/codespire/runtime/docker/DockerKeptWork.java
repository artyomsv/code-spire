package dev.codespire.runtime.docker;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.command.InspectContainerResponse;
import com.github.dockerjava.api.command.InspectVolumeResponse;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.model.AccessMode;
import com.github.dockerjava.api.model.Bind;
import com.github.dockerjava.api.model.Capability;
import com.github.dockerjava.api.model.Container;
import com.github.dockerjava.api.model.HostConfig;
import com.github.dockerjava.api.model.Volume;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RuntimeCallFailedException;
import dev.codespire.runtime.VerifyUnitSpec;
import dev.codespire.secrets.WithoutText;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * The finished work of a held build on this daemon: whether it is here, its upload to a build store, and its removal once
 * the store has it. Every answer that the daemon did not give is a {@link RuntimeCallFailedException}, never "it is gone".
 */
final class DockerKeptWork {

    /** The role of the container that sends a build to its store. A cancel stops it. */
    static final String UPLOAD = "store-upload";

    private static final System.Logger LOG = System.getLogger(DockerKeptWork.class.getName());

    private static final String COMMAND = "spire-handoff-store";

    private static final String HANDOFF_PATH = "/handoff";

    /** What the upload gives itself, so that it can still say why it did not end in time. */
    private static final Duration UPLOAD_BUDGET = Duration.ofMinutes(10);

    /** The longest that {@link #store} waits for its container. */
    static final Duration UPLOAD_WINDOW = UPLOAD_BUDGET.plusMinutes(1);

    private final DockerRunRuntime runtime;

    private final DockerClient client;

    private final DockerRunNetworks networks;

    DockerKeptWork(DockerRunRuntime runtime, DockerClient client, DockerRunNetworks networks) {
        this.runtime = runtime;
        this.client = client;
        this.networks = networks;
    }

    /** Whether a build may start from this one: its clone mounts the one volume, and needs no container. */
    boolean isCheckpointHere(RunHandle run) {
        return answered(() -> isVolumeHere(DockerRunRuntime.volumeName(run.runId(), VerifyUnitSpec.HANDOFF)));
    }

    /**
     * Whether the build can be checked and published from this disk. Both look at the ended agent and at the first publisher,
     * and mount what that one had. A removal takes the containers first, so a unit that is half gone is never whole.
     */
    boolean isWhole(RunHandle run) {
        return answered(() -> {
            Optional<String> publisher = runtime.containerOf(run.runId(), DockerRunRuntime.PUBLISHER);
            if (publisher.isEmpty() || runtime.containerOf(run.runId(), DockerRunRuntime.AGENT).isEmpty()) {
                return false;
            }
            Optional<Bind> handoff = handoffOf(inspected(publisher.orElseThrow()));
            return handoff.isPresent() && isVolumeHere(handoff.orElseThrow().getPath());
        });
    }

    private boolean answered(BooleanSupplier question) {
        try {
            return question.getAsBoolean();
        } catch (NotFoundException wentMeanwhile) {
            return false;
        } catch (RuntimeException unanswered) {
            throw new RuntimeCallFailedException("the Docker daemon did not say whether a finished build is here ("
                    + unanswered.getClass().getSimpleName() + ")");
        }
    }

    private boolean isVolumeHere(String name) {
        try {
            client.inspectVolumeCmd(name).exec();
            return true;
        } catch (NotFoundException gone) {
            return false;
        }
    }

    /**
     * Sends the build to its store with a container of its own, which is removed when it has ended, also after a failure.
     *
     * @param environment the link and the key. They go into this one container only
     * @param lines       gets each line of the container, which says whether the build was sent
     * @return true: this arm tried
     * @throws IllegalStateException when the build still runs or carries no hold; the build then stays where it is
     */
    boolean store(RunHandle run, Map<String, String> environment, Consumer<String> lines) {
        requireEnded(run, DockerRunRuntime.AGENT);
        InspectContainerResponse publisher = requireEnded(run, DockerRunRuntime.PUBLISHER);
        String name = DockerRunRuntime.volumeName(run.runId(), "store");
        Map<String, String> labels = labelsOf(run, publisher);
        removeEndedLeftover(name, labels);
        String upload = client.createContainerCmd(publisher.getImageId()).withName(name).withCmd(COMMAND)
                .withEnv(environmentOf(environment)).withLabels(labels)
                .withHostConfig(hostOf(publisher)).exec().getId();
        try {
            client.startContainerCmd(upload).exec();
            if (ContainerExit.await(client, upload, UPLOAD_WINDOW).isEmpty()) {
                LOG.log(System.Logger.Level.WARNING, "run " + run.runId() + ": the upload of its finished build did not end");
            }
            runtime.logLinesOf(upload).forEach(lines);
        } catch (IOException unreadable) {
            LOG.log(System.Logger.Level.WARNING, "run " + run.runId() + ": the log of its upload could not be read",
                    WithoutText.of(unreadable));
        } finally {
            removeUpload(run, upload);
        }
        return true;
    }

    private InspectContainerResponse requireEnded(RunHandle run, String role) {
        InspectContainerResponse container = inspected(runtime.containerOf(run.runId(), role)
                .orElseThrow(() -> new IllegalStateException("the finished build has no " + role + " container")));
        if (!"exited".equals(container.getState().getStatus())) {
            throw new IllegalStateException("a build is sent to its store only after its " + role + " has ended");
        }
        return container;
    }

    private InspectContainerResponse inspected(String id) {
        return client.inspectContainerCmd(id).exec();
    }

    /** A name proves nothing: only a container with the labels of an upload of this very build may go. */
    private void removeEndedLeftover(String name, Map<String, String> own) {
        InspectContainerResponse left;
        try {
            left = inspected(name);
        } catch (NotFoundException none) {
            return;
        }
        Map<String, String> labels = left.getConfig().getLabels();
        if (labels == null || !labels.entrySet().containsAll(own.entrySet())) {
            throw new IllegalStateException("a container that is no upload of this build has the name of its upload");
        }
        if (Boolean.TRUE.equals(left.getState().getRunning())) {
            throw new IllegalStateException("an upload of this build still runs");
        }
        client.removeContainerCmd(left.getId()).exec();
    }

    /**
     * Only what the caller gave: the first publisher's environment has the credential that writes to the forge, and an upload
     * must not get that.
     */
    private static List<String> environmentOf(Map<String, String> given) {
        List<String> variables = new ArrayList<>();
        given.forEach((name, value) -> variables.add(name + "=" + value));
        variables.add("SPIRE_HANDOFF_DIR=" + HANDOFF_PATH);
        variables.add("SPIRE_STORE_BUDGET_SECONDS=" + UPLOAD_BUDGET.toSeconds());
        return variables;
    }

    /** With the hold: one resource of a run without it would refuse every later publication and removal. */
    private static Map<String, String> labelsOf(RunHandle run, InspectContainerResponse publisher) {
        String hold = publisher.getConfig().getLabels().get(DockerRunRuntime.PUBLICATION_HOLD_LABEL);
        if (hold == null) {
            throw new IllegalStateException("only a held build is sent to a build store");
        }
        return Map.of(DockerRunRuntime.RUN_ID_LABEL, run.runId(), DockerRunRuntime.ROLE_LABEL, UPLOAD,
                DockerRunRuntime.PUBLICATION_HOLD_LABEL, hold);
    }

    /** The bounds of the first publisher and what it mounted, read-only: the handoff, and the company's CA file. */
    private static HostConfig hostOf(InspectContainerResponse publisher) {
        HostConfig first = publisher.getHostConfig();
        List<Bind> binds = new ArrayList<>();
        for (Bind bind : first.getBinds()) {
            binds.add(new Bind(bind.getPath(), new Volume(bind.getVolume().getPath()), AccessMode.ro));
        }
        return HostConfig.newHostConfig()
                .withBinds(binds)
                .withMemory(first.getMemory())
                .withNanoCPUs(first.getNanoCPUs())
                .withPidsLimit(DockerRunRuntime.PIDS_LIMIT)
                .withSecurityOpts(List.of("no-new-privileges"))
                .withCapDrop(Capability.ALL)
                .withAutoRemove(false);
    }

    private static Optional<Bind> handoffOf(InspectContainerResponse publisher) {
        Bind[] binds = publisher.getHostConfig().getBinds();
        return binds == null ? Optional.empty()
                : List.of(binds).stream().filter(bind -> HANDOFF_PATH.equals(bind.getVolume().getPath())).findFirst();
    }

    /**
     * It has a link and a key, so it goes also when this thread was told to stop: an upload that is cut changes no build. One
     * that stays has the hold label and has the next removal of the build against it.
     */
    private void removeUpload(RunHandle run, String upload) {
        boolean isInterrupted = Thread.interrupted(); // The client makes no call for a thread that has this flag.
        try {
            client.removeContainerCmd(upload).withForce(true).exec();
        } catch (NotFoundException gone) {
            // The outcome this call wanted.
        } catch (RuntimeException refused) {
            LOG.log(System.Logger.Level.WARNING, "run " + run.runId() + ": the container of its upload was not removed; it goes"
                    + " with the next removal of the build", WithoutText.of(refused));
        } finally {
            if (isInterrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** @return whether nothing of the build is left here; a second call finds nothing and says true */
    boolean drop(RunHandle run, PublicationKey binding) {
        removeAll(run, binding);
        return runtime.resourceLabels(run.runId()).isEmpty();
    }

    /**
     * The containers first and then the volumes and the networks that they hold. A daemon refusal is not success: it is
     * thrown, and the caller still owes the removal.
     *
     * @throws IllegalStateException when something here belongs to another binding; then nothing is removed
     */
    void removeAll(RunHandle run, PublicationKey binding) {
        if (runtime.resourceLabels(run.runId()).isEmpty()) {
            return;
        }
        runtime.requireHeld(run, binding);
        for (Container container : runtime.containersOf(run.runId())) {
            try {
                client.removeContainerCmd(container.getId()).withForce(true).exec();
            } catch (NotFoundException gone) { /* idempotent removal */ }
        }
        for (InspectVolumeResponse volume : runtime.volumesOf(run.runId())) {
            try {
                client.removeVolumeCmd(volume.getName()).exec();
            } catch (NotFoundException gone) { /* idempotent removal */ }
        }
        networks.removeNetworks(run.runId());
    }
}
