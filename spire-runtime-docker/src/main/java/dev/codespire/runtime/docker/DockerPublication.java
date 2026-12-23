package dev.codespire.runtime.docker;

import static dev.codespire.runtime.docker.DockerRunRuntime.*;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.core.command.WaitContainerResultCallback;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.PublicationRuntime.Observation;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** Replay the writer independently of the build. Never start a created writer during recovery. */
record DockerPublication(DockerRunRuntime runtime) {
    Finalization replay(Observation request, Consumer<String> lines) {
        String run = request.handle().runId();
        String name = volumeName(run, "publish-" + request.permitId());
        try {
            var writer = runtime.client().inspectContainerCmd(name).exec();
            requireBinding(request, writer.getConfig().getLabels());
            String status = writer.getState().getStatus();
            if ("created".equals(status)) return Finalization.salvaged(1, "Writer never started");
            if (!"exited".equals(status)) return Finalization.faulted("Writer has not ended");
            runtime.logLinesOf(writer.getId()).forEach(lines);
            return Finalization.salvaged(0, "Writer ended");
        } catch (NotFoundException gone) {
            return Finalization.salvaged(1, "Writer is gone");
        } catch (IOException unreadable) {
            return Finalization.salvaged(1, "Writer ended without a readable log");
        }
    }

    private boolean writerEnded(Observation request) {
        var client = runtime.client();
        var name = volumeName(request.handle().runId(), "publish-" + request.permitId());
        try {
            var writer = client.inspectContainerCmd(name).exec();
            requireBinding(request, writer.getConfig().getLabels());
            if ("exited".equals(writer.getState().getStatus())) return true;
            if (!"created".equals(writer.getState().getStatus())) return false;
            // Recovery waited for expiry. A non-force removal fails if a concurrent start won.
            client.removeContainerCmd(writer.getId()).exec();
            return true;
        } catch (NotFoundException absent) {
            return true;
        }
    }

    private void requireBinding(Observation request, java.util.Map<String, String> labels) {
        if (!request.handle().runId().equals(labels.get(RUN_ID_LABEL))
                || !request.binding().value().equals(labels.get(PUBLICATION_HOLD_LABEL))
                || !request.permitId().toString().equals(labels.get(PUBLICATION_PERMIT_LABEL)))
            throw new IllegalStateException("Publisher binding changed");
    }

    void probe(Observation request, Consumer<String> lines) {
        if (!writerEnded(request)) return;
        var client = runtime.client();
        var spec = request.spec();
        var probe = UUID.randomUUID();
        String id = runtime.createContainer(spec, spec.publisher(), DELIVERY, request.binding(), probe);
        try {
            client.startContainerCmd(id).exec();
            client.waitContainerCmd(id).exec(new WaitContainerResultCallback())
                    .awaitStatusCode(PUBLISHER_DRAIN_SECONDS, TimeUnit.SECONDS);
            runtime.logLinesOf(id).forEach(lines);
        } catch (IOException unreadable) {
            // No answer. The durable claim waits for the next read.
        } finally {
            try { client.removeContainerCmd(id).withForce(true).exec(); }
            catch (NotFoundException gone) { /* already removed */ }
        }
    }
}
