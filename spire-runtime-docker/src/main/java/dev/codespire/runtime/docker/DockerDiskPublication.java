package dev.codespire.runtime.docker;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.command.InspectContainerResponse;
import com.github.dockerjava.api.exception.ConflictException;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.core.command.WaitContainerResultCallback;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.HeldPublish;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * The publisher of a build that is read from its disk on this daemon. The container's name holds the permit, so a second call
 * finds the same publisher. An ended container can be pruned, so the caller's mark says whether one was started before.
 */
final class DockerDiskPublication {

    private final DockerRunRuntime runtime;

    private final DockerClient client;

    DockerDiskPublication(DockerRunRuntime runtime, DockerClient client) {
        this.runtime = runtime;
        this.client = client;
    }

    Finalization publish(RunHandle run, HeldPublish publish) {
        DockerStoredPublication.requireNames(run, publish);
        runtime.requireHeld(run, publish.binding());
        requireStoppedBuild(run);
        requireSameMounts(run, publish.publication());
        DockerStoredPublication.Permit permit =
                new DockerStoredPublication.Permit(run, publish.binding(), publish.permitId());
        Optional<InspectContainerResponse> found = found(permit);
        if (found.isEmpty()) {
            if (!publish.start().mayBeMade().getAsBoolean()) {
                return Finalization.faulted("the publisher of this permit was started before and is gone; none is made again");
            }
            if (!publish.start().allowed().getAsBoolean()) {
                return DockerRunRuntime.publicationCancelledBeforeStart(publish.lines());
            }
        }
        InspectContainerResponse publisher = found.isPresent() ? found.orElseThrow() : made(permit, publish.publication());
        DockerStoredPublication.requireIsFor(permit, publisher);
        return observed(publisher, publish);
    }

    /** It only goes on from a build that has ended: both original processes must have stopped. */
    private void requireStoppedBuild(RunHandle run) {
        for (String role : List.of(DockerRunRuntime.AGENT, DockerRunRuntime.PUBLISHER)) {
            if (!"exited".equals(original(run, role).getState().getStatus())) {
                throw new IllegalStateException("Publication requires stopped build processes");
            }
        }
    }

    /** The mounts must still be those of the trusted publisher, never the agent workspace. */
    private void requireSameMounts(RunHandle run, RunUnitSpec publication) {
        InspectContainerResponse original = original(run, DockerRunRuntime.PUBLISHER);
        if (!Set.copyOf(Arrays.asList(original.getHostConfig().getBinds()))
                .equals(Set.copyOf(runtime.bindsFor(publication, publication.publisher())))) {
            throw new IllegalArgumentException("Publication cannot change the retained publisher mounts");
        }
    }

    private InspectContainerResponse original(RunHandle run, String role) {
        return client.inspectContainerCmd(runtime.containerOf(run.runId(), role).orElseThrow()).exec();
    }

    private Optional<InspectContainerResponse> found(DockerStoredPublication.Permit permit) {
        try {
            return Optional.of(client.inspectContainerCmd(permit.containerName()).exec());
        } catch (NotFoundException absent) {
            return Optional.empty();
        }
    }

    private InspectContainerResponse made(DockerStoredPublication.Permit permit, RunUnitSpec publication) {
        try {
            runtime.createContainer(publication, publication.publisher(), DockerRunRuntime.DELIVERY, permit.binding(),
                    permit.id());
        } catch (ConflictException raced) {
            // Another observer of this same permit made it; its labels are read next.
        }
        return client.inspectContainerCmd(permit.containerName()).exec();
    }

    /** Starts it when it was only made, and waits for its end. */
    private Finalization observed(InspectContainerResponse publisher, HeldPublish publish) {
        if (DockerStoredPublication.CREATED.equals(publisher.getState().getStatus())) {
            if (!publish.start().allowed().getAsBoolean()) {
                return DockerRunRuntime.publicationCancelledBeforeStart(publish.lines());
            }
            if (!publish.start().marked().getAsBoolean()) {
                return Finalization.faulted(DockerStoredPublication.NOT_OURS);
            }
            DockerStoredPublication.start(client, publisher.getId());
        } else {
            publish.start().found().run();
        }
        // A cancel may have met a created-but-not-running container just before start. This
        // second read closes that window; an already exited publisher is still read below.
        if (!publish.start().allowed().getAsBoolean()) {
            runtime.killQuietly(publisher.getId());
        }
        return ended(publisher.getId(), publish);
    }

    private Finalization ended(String id, HeldPublish publish) {
        try {
            int exit = client.waitContainerCmd(id).exec(new WaitContainerResultCallback())
                    .awaitStatusCode(DockerRunRuntime.PUBLISHER_DRAIN_SECONDS, TimeUnit.SECONDS);
            runtime.logLinesOf(id).forEach(publish.lines());
            return Finalization.salvaged(exit, "publication exited " + exit);
        } catch (RuntimeException | IOException unobserved) {
            runtime.stopQuietly(id);
            return Finalization.faulted("publication could not be observed; retained for recovery ("
                    + unobserved.getClass().getSimpleName() + ")");
        }
    }
}
