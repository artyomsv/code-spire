package dev.codespire.runtime.docker;

import com.github.dockerjava.api.command.BuildImageResultCallback;
import com.github.dockerjava.api.command.InspectContainerResponse;
import com.github.dockerjava.api.command.InspectVolumeResponse;
import com.github.dockerjava.api.model.Container;
import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.EnterpriseEnvironment;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** Held units whose publisher image has a stand-in for the upload command, and the reads that show what is left of them. */
final class StoredUnits {
    static final PublicationKey KEY = new PublicationKey("a".repeat(64));
    static final PublicationKey OTHER = new PublicationKey("b".repeat(64));
    static final String FORGE_SECRET = "TEST-forge-secret";
    static final String ALPINE = "alpine:3.20";

    /** Alpine with an upload command that runs what TEST_SCRIPT says. */
    private static final String IMAGE = "spire-test-store-upload:TEST-it";

    private static boolean isBuilt;

    final DockerRunRuntime runtime = new DockerRunRuntime();
    private final List<String> ids = new ArrayList<>();

    private synchronized String image() {
        if (!isBuilt) {
            Path directory = null;
            try {
                directory = Files.createTempDirectory("TEST-store-upload-");
                Files.writeString(directory.resolve("Dockerfile"), "FROM " + ALPINE + "\n"
                        + "RUN printf '#!/bin/sh\\neval \"$TEST_SCRIPT\"\\n' > /usr/local/bin/spire-handoff-store"
                        + " && chmod 755 /usr/local/bin/spire-handoff-store\n");
                runtime.client().buildImageCmd(directory.toFile()).withTags(Set.of(IMAGE))
                        .exec(new BuildImageResultCallback()).awaitImageId();
                Files.delete(directory.resolve("Dockerfile"));
                Files.delete(directory);
                isBuilt = true;
            } catch (IOException failure) {
                throw new IllegalStateException("the test image could not be made in " + directory, failure);
            }
        }
        return IMAGE;
    }

    /** A name for a run that nothing on this daemon has. */
    String named(String suffix) {
        String id = "TEST-stored-" + suffix;
        clear(id);
        ids.add(id);
        return id;
    }

    /** A held build that has ended, with {@code TEST-bundle} in its handoff. */
    RunHandle finished(String suffix) {
        RunHandle handle = started(suffix, "echo TEST-bundle > /handoff/result");
        runtime.salvage(handle);
        return handle;
    }

    RunHandle started(String suffix, String agentScript) {
        return started(suffix, agentScript, "true");
    }

    RunHandle started(String suffix, String agentScript, String publisherScript) {
        return runtime.createHeld(unit(suffix, agentScript, publisherScript), KEY);
    }

    RunUnitSpec unit(String suffix, String agentScript, String publisherScript) {
        List<Mount> both = List.of(Mount.writable("ws", "/workspace"), Mount.writable("handoff", "/handoff"));
        return new RunUnitSpec(named(suffix), part("true", both), part(agentScript, both),
                new ContainerSpec(image(), List.of("sh", "-c", publisherScript), Map.of("SPIRE_PUSH_SECRET", FORGE_SECRET),
                        List.of(Mount.readOnly("handoff", "/handoff"))),
                EnterpriseEnvironment.NONE, EgressPolicy.OFF, 64L << 20, 500_000_000L, 16L << 20, Duration.ofSeconds(30));
    }

    static ContainerSpec part(String script, List<Mount> mounts) {
        return new ContainerSpec(ALPINE, List.of("sh", "-c", script), Map.of(), mounts);
    }

    List<Container> containers(String id) {
        return runtime.client().listContainersCmd().withShowAll(true)
                .withLabelFilter(Map.of(DockerRunRuntime.RUN_ID_LABEL, id)).exec();
    }

    List<InspectVolumeResponse> volumes(String id) {
        return runtime.client().listVolumesCmd()
                .withFilter("label", List.of(DockerRunRuntime.RUN_ID_LABEL + "=" + id)).exec().getVolumes();
    }

    int left(String id) {
        return containers(id).size() + volumes(id).size();
    }

    Optional<InspectContainerResponse> byRole(String id, String role) {
        return containers(id).stream().filter(found -> role.equals(found.getLabels().get(DockerRunRuntime.ROLE_LABEL)))
                .findFirst().map(found -> runtime.client().inspectContainerCmd(found.getId()).exec());
    }

    void removeRole(String id, String role) {
        runtime.client().removeContainerCmd(byRole(id, role).orElseThrow().getId()).withForce(true).exec();
    }

    void removeContainers(String id) {
        containers(id).forEach(found -> runtime.client().removeContainerCmd(found.getId()).withForce(true).exec());
    }

    static void until(BooleanSupplier happened) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (!happened.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("TEST waited 30 s for something that never happened");
            }
            Thread.sleep(50);
        }
    }

    boolean isRunning(String id, String role) {
        return byRole(id, role).map(found -> Boolean.TRUE.equals(found.getState().getRunning())).orElse(false);
    }

    private void clear(String id) {
        removeContainers(id);
        volumes(id).forEach(volume -> runtime.client().removeVolumeCmd(volume.getName()).exec());
    }

    void clearAll() {
        ids.forEach(this::clear);
    }
}
