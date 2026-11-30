package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.RegistryCredential;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Every shape of image reference the arm reads: where its registry is, which repository, which tag or digest. The
 * host also decides which registry is sent the credential, so a wrong host here is a credential sent elsewhere.
 */
class ImageReferenceTest {

    private static final String HOST = "registry.test-forge.example";

    private static final String REPOSITORY = HOST + "/test-org/test-image";

    private static final String UPPER_REPOSITORY = "REGISTRY.TEST-FORGE.EXAMPLE/test-org/test-image";

    private static final String DIGEST = "sha256:" + "a".repeat(64);

    private static final String CHALLENGE = "Bearer realm=\"https://auth.acme.example/token\",service=\"registry\"";

    private static void assertParsed(String image, ImageReference expected) {
        assertEquals(expected, ImageReference.parse(image), image);
    }

    private static Optional<String> authorizationFor(String credentialRegistry, String image) {
        RegistryCredential credential = new RegistryCredential(credentialRegistry, "test-user", "TEST-secret");
        return RegistryToken.request(CHALLENGE, ImageReference.parse(image), credential).build().headers()
                .firstValue("Authorization");
    }

    @Test
    void aTagAndADigestPullByTheDigestAndDropTheTag() {
        assertParsed(REPOSITORY + ":1.0@" + DIGEST,
                new ImageReference(HOST, "test-org/test-image", REPOSITORY, DIGEST, true));
    }

    @Test
    void aDigestAloneIsPinned() {
        assertParsed(REPOSITORY + "@" + DIGEST,
                new ImageReference(HOST, "test-org/test-image", REPOSITORY, DIGEST, true));
    }

    @Test
    void aPortBelongsToTheHostNotToTheTag() {
        assertParsed("localhost:5000/test-agent:2",
                new ImageReference("localhost:5000", "test-agent", "localhost:5000/test-agent", "2", false));
        assertParsed("localhost:5000/test-agent@" + DIGEST,
                new ImageReference("localhost:5000", "test-agent", "localhost:5000/test-agent", DIGEST, true));
        assertParsed("registry.acme.example:8443/test-org/test-image:3",
                new ImageReference("registry.acme.example:8443", "test-org/test-image",
                        "registry.acme.example:8443/test-org/test-image", "3", false));
    }

    @Test
    void aNameWithNoHostIsDockerHubAndASingleSegmentGetsTheLibraryPrefix() {
        assertParsed("test-image:24.04",
                new ImageReference("docker.io", "library/test-image", "test-image", "24.04", false));
        assertParsed("test-org/test-image:1",
                new ImageReference("docker.io", "test-org/test-image", "test-org/test-image", "1", false));
        assertEquals("registry-1.docker.io", ImageReference.parse("test-image:1").apiHost());
    }

    @Test
    void everyDockerHubAliasIsDockerHub() {
        assertParsed("index.docker.io/test-image:1",
                new ImageReference("docker.io", "library/test-image", "index.docker.io/test-image", "1", false));
        assertParsed("registry-1.docker.io/test-org/test-image:1", new ImageReference("docker.io",
                "test-org/test-image", "registry-1.docker.io/test-org/test-image", "1", false));
        assertParsed("DOCKER.IO/test-image:1",
                new ImageReference("docker.io", "library/test-image", "DOCKER.IO/test-image", "1", false));
    }

    @Test
    void anUppercaseHostIsKeptAsWrittenAndSpokenToOverHttps() {
        ImageReference reference = ImageReference.parse("Registry.Acme.Example/test-image:1");

        assertEquals(new ImageReference("Registry.Acme.Example", "test-image", "Registry.Acme.Example/test-image",
                "1", false), reference);
        assertEquals("https", reference.scheme());
        assertEquals("http", ImageReference.parse("LOCALHOST:5000/test-image:1").scheme());
    }

    @Test
    void aMissingTagALatestTagAnEmptyTagAndABlankReferenceAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> ImageReference.parse(REPOSITORY));
        assertThrows(IllegalArgumentException.class, () -> ImageReference.parse("localhost:5000/test-image"));
        assertThrows(IllegalArgumentException.class, () -> ImageReference.parse(REPOSITORY + ":latest"));
        assertThrows(IllegalArgumentException.class, () -> ImageReference.parse(REPOSITORY + ":"));
        assertThrows(IllegalArgumentException.class, () -> ImageReference.parse(""));
        assertThrows(IllegalArgumentException.class, () -> ImageReference.parse("   "));
        assertThrows(IllegalArgumentException.class, () -> ImageReference.parse(null));
    }

    @Test
    void aDigestWithNoRepositoryIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> ImageReference.parse("@" + DIGEST));
    }

    @Test
    void theCredentialGoesToItsRegistryWhateverTheCaseOrDockerHubAlias() {
        assertTrue(authorizationFor(HOST.toUpperCase(java.util.Locale.ROOT), REPOSITORY + ":1").isPresent());
        assertTrue(authorizationFor(HOST, UPPER_REPOSITORY + ":1").isPresent());
        assertTrue(authorizationFor("index.docker.io", "test-image:1").isPresent());
        assertTrue(authorizationFor("docker.io", "registry-1.docker.io/test-org/test-image:1").isPresent());
    }

    @Test
    void theCredentialOfAnotherRegistryIsNotSent() {
        assertFalse(authorizationFor("registry.acme.example", REPOSITORY + ":1").isPresent());
        assertFalse(authorizationFor(HOST, "test-image:1").isPresent());
        assertFalse(authorizationFor("localhost:5000", "localhost:5001/test-image:1").isPresent());
    }
}
