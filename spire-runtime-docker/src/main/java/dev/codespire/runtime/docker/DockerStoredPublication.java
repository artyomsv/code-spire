package dev.codespire.runtime.docker;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.command.InspectContainerResponse;
import com.github.dockerjava.api.exception.ConflictException;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.exception.NotModifiedException;
import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.HeldPublish;
import dev.codespire.runtime.HeldStart;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.PublisherImages;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.RuntimeCallFailedException;
import dev.codespire.runtime.StoreLink;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * The publisher of a build that is read from a build store. Nothing of the build has to be here: no container, no volume and
 * no network. The container's name holds the permit, so a second call finds the same publisher and never makes another one.
 * That a publisher was here before is known from the caller's mark only, because an ended container can be pruned.
 */
final class DockerStoredPublication {

    /** From the start of the publisher to its end: the download, a clone and the push. The pull of its image comes before. */
    static final Duration WINDOW = Duration.ofMinutes(10);

    /** The daemon's words for a container that does nothing now and will not by itself. */
    private static final Set<String> NOT_AT_WORK = Set.of("created", "exited", "dead");

    static final String CREATED = "created";

    static final String NOT_OURS = "this publication has another owner, or its worker stops; its publisher was not started";

    private final DockerRunRuntime runtime;

    private final DockerClient client;

    DockerStoredPublication(DockerRunRuntime runtime, DockerClient client) {
        this.runtime = runtime;
        this.client = client;
    }

    /** One permit, whose publisher has the description {@code publication}. */
    record Permit(RunHandle run, PublicationKey binding, UUID id) {
        String containerName() {
            return DockerRunRuntime.volumeName(run.runId(), "publish-" + id);
        }
    }

    /** What a publisher without a mount gets its build from: a link, or nothing. With nothing it may only be found, not started. */
    static boolean isFor(ContainerSpec publisher) {
        return StoreLink.isIn(publisher) || publisher.mounts().isEmpty();
    }

    /** What to do with one publication. */
    record Asked(RunUnitSpec publication, HeldStart start, Consumer<String> lines, HeldPublish.StoredImage image) {
        boolean hasTheBuild() {
            return StoreLink.isIn(publication.publisher());
        }

        boolean mayStart() {
            return hasTheBuild() && start.allowed().getAsBoolean();
        }
    }

    Finalization publish(RunHandle run, HeldPublish publish) {
        requireNames(run, publish);
        return publish(new Permit(run, publish.binding(), publish.permitId()),
                new Asked(publish.publication(), publish.start(), publish.lines(), publish.storedImage()));
    }

    static void requireNames(RunHandle run, HeldPublish publish) {
        if (!run.runId().equals(publish.publication().runId())) {
            throw new IllegalArgumentException("A publication must name its retained run");
        }
    }

    Finalization publish(Permit permit, Asked asked) {
        requireNoDisk(asked.publication().publisher());
        runtime.requireOnly(permit.binding(), permit.run());
        Optional<InspectContainerResponse> found = foundOrMade(permit, asked);
        if (found.isEmpty()) {
            return DockerRunRuntime.publicationCancelledBeforeStart(asked.lines());
        }
        InspectContainerResponse publisher = found.orElseThrow();
        requireIsFor(permit, publisher);
        if (CREATED.equals(publisher.getState().getStatus())) {
            if (!asked.mayStart()) {
                return DockerRunRuntime.publicationCancelledBeforeStart(asked.lines());
            }
            if (!asked.start().marked().getAsBoolean()) {
                return Finalization.faulted(NOT_OURS);
            }
            start(client, publisher.getId());
        } else {
            asked.start().found().run();
        }
        // A cancel may have met the container just before its start. One that is only observed goes on: it may push now.
        if (asked.hasTheBuild() && !asked.start().allowed().getAsBoolean()) {
            runtime.killQuietly(publisher.getId());
        }
        return ended(publisher.getId(), asked.lines());
    }

    /** Empty when there is none and none may be made. */
    private Optional<InspectContainerResponse> foundOrMade(Permit permit, Asked asked) {
        try {
            return Optional.of(inspected(permit));
        } catch (NotFoundException absent) {
            return asked.mayStart() ? Optional.of(made(permit, asked)) : Optional.empty();
        }
    }

    /** A link and a disk would be two answers to one question. The agent's workspace is a volume of the run too. */
    private static void requireNoDisk(ContainerSpec publisher) {
        if (!publisher.mounts().isEmpty()) {
            throw new IllegalArgumentException("A publisher that reads a build store mounts nothing of the build");
        }
    }

    private InspectContainerResponse inspected(Permit permit) {
        return client.inspectContainerCmd(permit.containerName()).exec();
    }

    private InspectContainerResponse made(Permit permit, Asked asked) {
        RunUnitSpec publication = asked.publication();
        ContainerSpec publisher = publication.publisher();
        if (asked.image() == HeldPublish.StoredImage.ALLOW_PULL) {
            runtime.ensureImage(publisher.image()); // Repair or missing object, outside the image preflight.
        }
        try {
            runtime.createLocal(publication, publisher,
                    new DockerRunRuntime.Labels(DockerRunRuntime.DELIVERY, permit.binding(), permit.id()));
        } catch (NotFoundException missing) {
            if (runtime.inspectPublisherImage(publisher.image()) == PublisherImages.Presence.ABSENT) {
                throw new PublisherImages.Missing();
            }
            throw missing;
        } catch (ConflictException raced) {
            // Another observer of this same permit made it; its labels are read next.
        }
        return inspected(permit);
    }

    static void requireIsFor(Permit permit, InspectContainerResponse publisher) {
        Map<String, String> labels = publisher.getConfig().getLabels();
        if (!permit.run().runId().equals(labels.get(DockerRunRuntime.RUN_ID_LABEL))
                || !permit.binding().value().equals(labels.get(DockerRunRuntime.PUBLICATION_HOLD_LABEL))
                || !permit.id().toString().equals(labels.get(DockerRunRuntime.PUBLICATION_PERMIT_LABEL))) {
            throw new IllegalStateException("The publisher instance does not match its permit");
        }
    }

    static void start(DockerClient client, String id) {
        try {
            client.startContainerCmd(id).exec();
        } catch (NotModifiedException alreadyStarted) {
            // Another observer of this same durable permit reached the same created instance.
        }
    }

    /** A thread that was told to stop leaves the publisher at work: the next worker finds it by its name and reads its end. */
    private Finalization ended(String id, Consumer<String> lines) {
        OptionalInt exit = ContainerExit.await(client, id, WINDOW);
        if (exit.isEmpty()) {
            if (!Thread.currentThread().isInterrupted()) {
                runtime.stopQuietly(id);
            }
            return Finalization.faulted("publication could not be observed; retained for recovery");
        }
        List<String> said;
        try {
            said = runtime.logLinesOf(id);
        } catch (IOException | RuntimeException unreadable) {
            return Finalization.faulted("publication ended and its log could not be read ("
                    + unreadable.getClass().getSimpleName() + ")");
        }
        if (Thread.currentThread().isInterrupted()) {
            return Finalization.faulted("publication ended and its log was not read to the end");
        }
        said.forEach(lines);
        return Finalization.salvaged(exit.getAsInt(), "publication exited " + exit.getAsInt());
    }

    /** Whether no publisher of this permit is here, started or not. */
    boolean isGone(RunHandle run, UUID permitId) {
        try {
            client.inspectContainerCmd(DockerRunRuntime.volumeName(run.runId(), "publish-" + permitId)).exec();
            return false;
        } catch (NotFoundException gone) {
            return true;
        } catch (RuntimeException unanswered) {
            throw new RuntimeCallFailedException("the Docker daemon did not say whether a publisher is here ("
                    + unanswered.getClass().getSimpleName() + ")");
        }
    }

    /** Removes the publisher of a permit that was given back, so that the next permit of the same delivery makes a new one. */
    void takeBack(Permit permit) {
        InspectContainerResponse publisher;
        try {
            publisher = inspected(permit);
        } catch (NotFoundException gone) {
            return;
        }
        requireIsFor(permit, publisher);
        if (!NOT_AT_WORK.contains(publisher.getState().getStatus())) {
            throw new IllegalStateException("The publisher of this permit has not ended");
        }
        try {
            client.removeContainerCmd(publisher.getId()).exec();
        } catch (NotFoundException gone) { /* idempotent removal */ }
    }
}
