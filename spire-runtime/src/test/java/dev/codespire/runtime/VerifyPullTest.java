package dev.codespire.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The login for the images of a verify's checks, and what a verify says when such an image does not come. */
class VerifyPullTest {
    private static final RegistryCredential LOGIN =
            new RegistryCredential("registry.example.invalid", "TEST-user", "TEST-pull-value");
    private static final ImagePull PULL = new ImagePull(LOGIN, Set.of("registry.example.invalid/check"));
    private static final VerifyRun.Check PASSED = new VerifyRun.Check(0, 1, List.of());
    private static final VerifyRun.Check NEVER_RAN = new VerifyRun.Check(null, 0, List.of());

    private static VerifyUnitSpec spec() {
        UUID attempt = UUID.randomUUID();
        Mount workspace = Mount.writable(VerifyUnitSpec.VOLUME_PREFIX + attempt, VerifyUnitSpec.WORKSPACE_PATH);
        ContainerSpec prepare = new ContainerSpec("TEST-publisher", List.of("spire-verify-prepare"), Map.of(),
                List.of(Mount.readOnly(VerifyUnitSpec.HANDOFF, "/handoff"), workspace));
        ContainerSpec check = new ContainerSpec("registry.example.invalid/check", List.of("make"), Map.of(),
                List.of(workspace), List.of("/bin/sh", "-c"));
        return new VerifyUnitSpec("TEST-run", attempt, prepare, List.of(check), EnterpriseEnvironment.NONE, 1, 1, 1,
                Duration.ofSeconds(60));
    }

    @Test
    void aVerifyHasNoLoginOfItsOwnUntilItGetsOne() {
        assertNull(spec().pull());
        assertEquals(PULL, spec().withPull(PULL).pull());
    }

    @Test
    void theLoginAndTheInternetSettingDoNotRemoveEachOther() {
        CheckInternet open = CheckInternet.through(new EgressPolicy(EgressPolicy.Mode.REPORT, Set.of()));

        assertEquals(PULL, spec().withPull(PULL).withInternet(open).pull());
        assertEquals(open, spec().withInternet(open).withPull(PULL).internet());
    }

    @Test
    void theTextOfAVerifyHasNoLoginAndNoAddress() {
        String text = spec().withPull(PULL) + " " + PULL;

        for (String hidden : List.of("TEST-pull-value", "TEST-user", "registry.example.invalid")) {
            assertFalse(text.contains(hidden), text);
        }
    }

    @Test
    void anImageIsUnavailableOnlyWhenTheRuntimeSaysSo() {
        VerifyRun run = new VerifyRun("TEST-head", VerifyRun.Prepare.PREPARED, List.of(PASSED, NEVER_RAN), false);

        assertFalse(run.imageUnavailable());
        assertTrue(run.withImageUnavailable().imageUnavailable());
        assertEquals(run.checks(), run.withImageUnavailable().checks());
    }

    @Test
    void aCheckThatRanHadItsImage() {
        VerifyRun ran = new VerifyRun("TEST-head", VerifyRun.Prepare.PREPARED, List.of(PASSED), false);
        VerifyRun none = new VerifyRun("TEST-head", VerifyRun.Prepare.PREPARED, List.of(), false);

        assertThrows(IllegalArgumentException.class, ran::withImageUnavailable);
        assertThrows(IllegalArgumentException.class, none::withImageUnavailable);
    }

    @Test
    void everyNameOfDockerHubIsDockerHub() {
        for (String hub : List.of("docker.io", "index.docker.io", "registry-1.docker.io", "Docker.IO")) {
            assertTrue(new RegistryCredential(hub, "TEST-user", "TEST").isForDockerHub(), hub);
        }
        assertFalse(LOGIN.isForDockerHub());
        assertFalse(new RegistryCredential("docker.io.example.invalid", "TEST-user", "TEST").isForDockerHub());
    }

    @Test
    void aLoginWithNoSecretIsRefusedWithoutItsAddress() {
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> new RegistryCredential("registry.example.invalid", "TEST-user", " "));

        assertFalse(refused.getMessage().contains("registry.example.invalid"), refused.getMessage());
    }
}
