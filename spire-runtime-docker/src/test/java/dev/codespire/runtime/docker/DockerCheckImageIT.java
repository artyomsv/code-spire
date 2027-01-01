package dev.codespire.runtime.docker;

import com.github.dockerjava.api.command.InspectContainerResponse;
import com.github.dockerjava.api.model.Container;
import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.EnterpriseEnvironment;
import dev.codespire.runtime.ImagePull;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.RegistryCredential;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.VerifyRun;
import dev.codespire.runtime.VerifyUnitSpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import java.util.logging.StreamHandler;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The image of a check from a real registry that asks for a password, on a real daemon. */
class DockerCheckImageIT {
    private static final PublicationKey KEY = new PublicationKey("a".repeat(64));
    private static final String LOCAL_IMAGE = "alpine:3.20";
    private static final String PREPARE = "echo '{\"event\":\"prepared\",\"head\":\"" + "b".repeat(40) + "\"}'";
    private static final long MEMORY = 64L * 1024 * 1024;
    private static final long CPUS = 500_000_000L;
    private static final long DISK = 16L * 1024 * 1024;
    /** The password is written in two parts, so that only the control file and a real leak have it whole. */
    private static final String SEARCH = "S=TEST-SECRET-; S=${S}NOT-REAL; echo $S > /tmp/control; env | grep -c $S; "
            + "find / \\( -path /proc -o -path /sys -o -path /dev \\) -prune -o -type f -print0 2>/dev/null"
            + " | xargs -0 grep -ls $S; true";

    private final DockerRunRuntime runtime = new DockerRunRuntime();
    private final UUID attempt = UUID.randomUUID();
    private PasswordRegistry registry;
    private String savedImage;
    private RunHandle held;

    @BeforeEach
    void aBuildAndASavedImage() throws Exception {
        runtime.ensureImage(LOCAL_IMAGE);
        registry = PasswordRegistry.start(runtime);
        savedImage = registry.save(LOCAL_IMAGE);
        held = aHeldBuild();
    }

    @AfterEach
    void cleanup() {
        if (held != null) {
            runtime.removeVerify(held, attempt);
            runtime.destroyHeld(held, KEY);
        }
        if (registry == null) return;
        if (savedImage != null) registry.remove(savedImage);
        registry.close();
    }

    private RunHandle aHeldBuild() {
        ContainerSpec writer = new ContainerSpec(LOCAL_IMAGE, List.of("sh", "-c", "true"), Map.of(),
                List.of(Mount.writable("ws", "/workspace"), Mount.writable("handoff", "/handoff")));
        ContainerSpec publisher = new ContainerSpec(LOCAL_IMAGE, List.of("sh", "-c", "true"), Map.of(),
                List.of(Mount.readOnly("handoff", "/handoff")));
        RunHandle handle = runtime.createHeld(new RunUnitSpec("TEST-check-image-" + attempt, writer, writer, publisher,
                EnterpriseEnvironment.NONE, EgressPolicy.OFF, MEMORY, CPUS, DISK, Duration.ofSeconds(15)), KEY);
        runtime.salvage(handle);
        return handle;
    }

    private ContainerSpec check(String image, String command) {
        return new ContainerSpec(image, List.of(command), Map.of(), List.of(workspace()), List.of("/bin/sh", "-c"));
    }

    private Mount workspace() {
        return Mount.writable(VerifyUnitSpec.VOLUME_PREFIX + attempt, VerifyUnitSpec.WORKSPACE_PATH);
    }

    private VerifyRun verify(RegistryCredential login, ContainerSpec... checks) {
        return verify(login, Duration.ofMinutes(2), List.of(checks));
    }

    private VerifyRun verify(RegistryCredential login, Duration timeout, List<ContainerSpec> checks) {
        ContainerSpec prepare = new ContainerSpec(LOCAL_IMAGE, List.of("sh", "-c", PREPARE), Map.of(),
                List.of(Mount.readOnly(VerifyUnitSpec.HANDOFF, "/handoff"), workspace()));
        Set<String> images = checks.stream().map(ContainerSpec::image).collect(Collectors.toSet());
        VerifyUnitSpec spec = new VerifyUnitSpec(held.runId(), attempt, prepare, checks,
                EnterpriseEnvironment.NONE, MEMORY, CPUS, DISK, timeout).withPull(login == null ? null : new ImagePull(login, images));
        return runtime.verifyHeld(held, KEY, spec, () -> true);
    }

    private static List<Integer> exits(VerifyRun run) {
        return run.checks().stream().map(VerifyRun.Check::exitCode).toList();
    }

    @Test
    void aCheckRunsInAnImageThatOnlyItsLoginCanPull() {
        VerifyRun run = verify(registry.login(PasswordRegistry.PASSWORD), check(savedImage, "echo TEST-ran"));

        assertEquals(List.of(0), exits(run), run.toString());
        assertEquals(List.of("TEST-ran"), run.checks().getFirst().tail());
        assertFalse(run.imageUnavailable());
    }

    @Test
    void aRefusedLoginAndNoLoginAreImageUnavailable() {
        VerifyRun refused = verify(registry.login("TEST-WRONG"), check(savedImage, "echo TEST-never"));

        assertTrue(refused.imageUnavailable());
        assertEquals(Arrays.asList((Integer) null), exits(refused));
        runtime.removeVerify(held, attempt);
        assertTrue(verify(null, check(savedImage, "echo TEST-never")).imageUnavailable());
    }

    @Test
    void theImageOfTheSecondCheckCountsTooAndTheFirstResultIsKept() {
        VerifyRun run = verify(registry.login(PasswordRegistry.PASSWORD), check(savedImage, "echo TEST-first"),
                check(registry.absentImage(), "echo TEST-never"), check(savedImage, "echo TEST-never"));

        assertTrue(run.imageUnavailable());
        assertFalse(run.timedOut());
        assertEquals(2, run.checks().size());
        assertEquals(List.of("TEST-first"), run.checks().get(0).tail());
        assertNull(run.checks().get(1).exitCode());
    }

    /** The image can be there: nobody waited long enough to know. */
    @Test
    void aPullThatTheTimeLimitOfTheVerifyEndsIsATimeout() {
        registry.fallSilent();
        try {
            VerifyRun run = verify(registry.login(PasswordRegistry.PASSWORD), Duration.ofSeconds(20),
                    List.of(check(savedImage, "echo TEST-never")));

            assertEquals(VerifyRun.Prepare.PREPARED, run.prepare(), "the case this test is for");
            assertTrue(run.timedOut());
            assertFalse(run.imageUnavailable());
        } finally {
            registry.answerAgain();
        }
    }

    /** The daemon repeats what it refuses, and for an image that is the address of the registry. */
    @Test
    void theDaemonsWordsAboutACheckWithALoginAreNotLogged() {
        ContainerSpec nameless = new ContainerSpec(savedImage, List.of("true"), Map.of("", "TEST-daemon-repeats-this"),
                List.of(workspace()), List.of("/bin/sh", "-c"));
        Logger root = Logger.getLogger("");
        ByteArrayOutputStream log = new ByteArrayOutputStream();
        StreamHandler listener = new StreamHandler(log, new SimpleFormatter());
        root.addHandler(listener);
        try {
            assertNull(verify(registry.login(PasswordRegistry.PASSWORD), nameless).checks().getFirst().exitCode());
        } finally {
            root.removeHandler(listener);
            listener.close();
        }
        assertTrue(log.toString().contains("could not be created"), log.toString());
        assertFalse(log.toString().contains("TEST-daemon-repeats-this"), log.toString());
    }

    /** A check can say anything with its exit code, 127 for a tool that is missing too. */
    @Test
    void aCheckThatRanAndFailedIsNotImageUnavailable() {
        VerifyRun run = verify(registry.login(PasswordRegistry.PASSWORD), check(savedImage, "exit 127"));

        assertEquals(List.of(127), exits(run));
        assertFalse(run.imageUnavailable());
    }

    @Test
    void aCheckSeesNoLoginInItsEnvironmentFilesOrMounts() {
        VerifyRun run = verify(registry.login(PasswordRegistry.PASSWORD), check(savedImage, SEARCH));

        assertEquals(List.of("0", "/tmp/control"), run.checks().getFirst().tail(),
                "the variables, and the files that have the login");
        InspectContainerResponse container = theCheckContainer();
        assertFalse(Arrays.toString(container.getConfig().getEnv()).contains("TEST-"), "the user or the password");
        assertFalse(container.getConfig().getLabels().toString().contains(PasswordRegistry.PASSWORD));
        List<String> mounts = container.getMounts().stream().map(mount -> mount.getDestination().getPath()).toList();
        assertEquals(List.of(VerifyUnitSpec.WORKSPACE_PATH), mounts);
    }

    private InspectContainerResponse theCheckContainer() {
        List<String> ids = new ArrayList<>();
        for (Container container : runtime.client().listContainersCmd().withShowAll(true)
                .withLabelFilter(Map.of(DockerRunRuntime.VERIFY_ATTEMPT_LABEL, attempt.toString())).exec()) {
            if (container.getNames()[0].endsWith("-check-0")) ids.add(container.getId());
        }
        assertEquals(1, ids.size());
        return runtime.client().inspectContainerCmd(ids.getFirst()).exec();
    }
}
