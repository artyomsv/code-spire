package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.secrets.SecretScrub;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class LiveSecretsTest {
    private static final String RUN = "TEST-held-run";
    private static final String STORE = RUN + LiveSecrets.STORE;
    private static final String PUBLICATION = RUN + WorkRunWorker.PUBLICATION_SECRETS;
    private static final String OTHER = RUN + "-other";
    private final String check = RUN + WorkVerifyWorker.CHECK_SECRETS + UUID.randomUUID();

    @AfterEach
    void forgetRegistrations() {
        LiveSecrets.forget(RUN);
        LiveSecrets.forget(PUBLICATION);
        LiveSecrets.forget(OTHER);
        LiveSecrets.forget(check);
    }

    private static void register(String key, String value) {
        LiveSecrets.register(key, () -> SecretScrub.of(List.of(new SecretScrub.Credential(null, value))));
        assertEquals(SecretScrub.REDACTED, LiveSecrets.clean(value));
    }

    @Test
    void releaseForgetsOnlyTheBuildEvenWhenRepeated() {
        register(RUN, "TEST-build-credential");
        register(STORE, "TEST-store-credential");
        register(PUBLICATION, "TEST-publication-credential");
        register(OTHER, "TEST-other-credential");
        register(check, "TEST-check-credential");

        for (int pass = 0; pass < 2; pass++) {
            LiveSecrets.forgetBuild(RUN);
            assertEquals("TEST-build-credential", LiveSecrets.clean("TEST-build-credential"));
            assertEquals("TEST-store-credential", LiveSecrets.clean("TEST-store-credential"));
            assertEquals("TEST-publication-credential", LiveSecrets.clean("TEST-publication-credential"));
            assertEquals(SecretScrub.REDACTED, LiveSecrets.clean("TEST-other-credential"));
            assertEquals(SecretScrub.REDACTED, LiveSecrets.clean("TEST-check-credential"));
        }
    }

    @Test
    void releaseForgetsAStoreOrPublicationHeldAlone() {
        for (String key : List.of(STORE, PUBLICATION)) {
            String value = "TEST-only-" + key;
            register(key, value);
            LiveSecrets.forgetBuild(RUN);
            assertEquals(value, LiveSecrets.clean(value));
        }
    }

    @Test
    void forgettingAPermitKeepsTheBuildAndStoreProtected() {
        register(RUN, "TEST-build-credential");
        register(STORE, "TEST-store-credential");
        register(PUBLICATION, "TEST-publication-credential");

        LiveSecrets.forget(PUBLICATION);

        assertEquals("TEST-publication-credential", LiveSecrets.clean("TEST-publication-credential"));
        assertEquals(SecretScrub.REDACTED, LiveSecrets.clean("TEST-build-credential"));
        assertEquals(SecretScrub.REDACTED, LiveSecrets.clean("TEST-store-credential"));
    }

    @Test
    void snapshotStripsOnlyOneTerminalSuffixAndKeepsOtherColons() {
        String id = "TEST-run::a:store:b:publication:c";
        String other = "TEST-run::d:publication";
        Set<String> expected = new HashSet<>(LiveSecrets.candidateRunIds());
        expected.addAll(Set.of(id, other));
        try (TestLogSecrets secrets = new TestLogSecrets()) {
            secrets.hold(id);
            secrets.hold(id + LiveSecrets.STORE);
            secrets.hold(id + WorkRunWorker.PUBLICATION_SECRETS);
            secrets.hold(other + LiveSecrets.STORE);
            secrets.hold(check);
            secrets.hold("sign-in:" + UUID.randomUUID());
            Set<String> snapshot = LiveSecrets.candidateRunIds();
            secrets.hold(OTHER);
            assertEquals(expected, snapshot);
        }
    }
}
