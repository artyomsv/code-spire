package dev.codespire.orchestrator.factory;

import java.util.List;
import java.util.UUID;

/** Made-up {@link FixSetup} values for the unit tests of {@code /fix}. */
final class FixSetupFixtures {

    static final FixSetup.Account FACTORY = new FixSetup.Account(true, "TEST-bot", "900001");
    static final FixSetup.Account REVIEWER = new FixSetup.Account(true, "TEST-reviewer", "900002");

    private FixSetupFixtures() {
    }

    static BuildDefaults.Defaults build(String harness, String effort, String payWith) {
        return build(harness, effort, payWith, null);
    }

    /** @param toolchain the listed agent image the setup names, or null for the harness's own */
    static BuildDefaults.Defaults build(String harness, String effort, String payWith, String toolchain) {
        return new BuildDefaults.Defaults(3, "main", harness, "TEST-model", effort, payWith, List.of(),
                BuildDefaults.DEFAULT_VERIFY_SECONDS, "TEST-operator", null, BuildDefaults.COMPOSED, toolchain, null);
    }

    static FixSetup.Repository repository(UUID id) {
        return new FixSetup.Repository(id, "TEST-ws/TEST-repo", "github", "https://forge.example.test", true);
    }

    /** Switched on, with both accounts and as installed for the internet. */
    static FixSetup on(UUID id, BuildDefaults.Defaults build) {
        return new FixSetup(repository(id), true, build, null, FACTORY, REVIEWER);
    }
}
