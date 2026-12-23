package dev.codespire.runworker;

import dev.codespire.runtime.StoreLink;
import dev.codespire.secrets.SecretScrub;
import dev.codespire.secrets.SignedLinkSecrets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** The links to a build store and the data key of a finished build, as the environment of a container has them. */
final class StoreSecrets {

    static final String PUT_LINK = "SPIRE_STORE_PUT_URL";

    static final String KEY = "SPIRE_STORE_KEY";

    /** The run that made the object: its content opens only with this name. */
    static final String RUN = "SPIRE_STORE_RUN";

    private StoreSecrets() {
    }

    /**
     * From here on no log line of this worker holds them. Called before any container is told them.
     *
     * @param objectRun the run that made the object: one build has one user at a time, and they end with that run
     */
    static void register(String objectRun, Map<String, String> environment) {
        LiveSecrets.register(objectRun + LiveSecrets.STORE, () -> SecretScrub.of(secretsIn(environment)));
    }

    private static List<SecretScrub.Credential> secretsIn(Map<String, String> environment) {
        List<SecretScrub.Credential> secrets = new ArrayList<>(SignedLinkSecrets.of(environment.get(PUT_LINK)));
        secrets.addAll(SignedLinkSecrets.of(environment.get(StoreLink.VARIABLE)));
        secrets.add(new SecretScrub.Credential(null, environment.get(KEY)));
        return secrets;
    }
}
