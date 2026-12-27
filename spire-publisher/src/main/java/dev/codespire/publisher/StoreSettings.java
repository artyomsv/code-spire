package dev.codespire.publisher;

import dev.codespire.encryption.KeptWorkCipher;
import dev.codespire.secrets.SecretScrub;
import dev.codespire.secrets.SignedLinkSecrets;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * One signed link to one object, and the key that its content is encrypted with: what the run worker puts in the
 * environment of a trusted container. The container never gets the keys of the store.
 */
final class StoreSettings {

    static final String PUT_URL = "SPIRE_STORE_PUT_URL";
    static final String GET_URL = "SPIRE_STORE_GET_URL";
    static final String KEY = "SPIRE_STORE_KEY";
    /** An address of the store that the run worker checked, for a container that can look up no name ({@link StoreRoute}). */
    static final String ADDRESS = "SPIRE_STORE_ADDRESS";
    /** The SHA-256 of the bundle that is uploaded, as the gate reported it ({@link StoreBundle}). */
    static final String BUNDLE = "SPIRE_STORE_BUNDLE";
    /** The run whose work the object is: not always the run of this container, because a build may start from another. */
    static final String RUN = "SPIRE_STORE_RUN";

    private final URI link;

    private final KeptWorkCipher cipher;

    private StoreSettings(URI link, KeptWorkCipher cipher) {
        this.link = link;
        this.cipher = cipher;
    }

    /** Whether the bundles of this container come from the store. Without a link they are on the disk. */
    static boolean isReadFromStore(Map<String, String> env) {
        String link = env.get(GET_URL);
        return link != null && !link.isBlank();
    }

    static StoreSettings toWrite(Map<String, String> env) {
        return of(env, PUT_URL);
    }

    static StoreSettings toRead(Map<String, String> env) {
        return of(env, GET_URL);
    }

    /** No refusal quotes a value: the link and the key are secrets. */
    private static StoreSettings of(Map<String, String> env, String linkName) {
        KeptWorkCipher cipher = new KeptWorkCipher(Env.required(env, KEY), Env.required(env, RUN));
        return new StoreSettings(linkFrom(Env.required(env, linkName), linkName), cipher);
    }

    private static URI linkFrom(String value, String name) {
        URI link;
        try {
            link = URI.create(value.strip());
        } catch (IllegalArgumentException malformed) {
            throw new IllegalArgumentException(name + " is not a link");
        }
        boolean isWeb = "https".equalsIgnoreCase(link.getScheme()) || "http".equalsIgnoreCase(link.getScheme());
        if (!isWeb || link.getHost() == null) {
            throw new IllegalArgumentException(name + " is not a link");
        }
        return link;
    }

    /** What no line of this container may hold, whatever is set. */
    static List<SecretScrub.Credential> secretsIn(Map<String, String> env) {
        List<SecretScrub.Credential> secrets = new ArrayList<>(SignedLinkSecrets.of(env.get(PUT_URL)));
        secrets.addAll(SignedLinkSecrets.of(env.get(GET_URL)));
        secrets.add(new SecretScrub.Credential(null, env.get(KEY)));
        return secrets;
    }

    URI link() {
        return link;
    }

    KeptWorkCipher cipher() {
        return cipher;
    }
}
