package dev.codespire.runtime.k8s;

import static dev.codespire.runtime.k8s.RecordedRegistry.BASE;
import static dev.codespire.runtime.k8s.RecordedRegistry.CONFIG_DIGEST;
import static dev.codespire.runtime.k8s.RecordedRegistry.REPOSITORY;
import static dev.codespire.runtime.k8s.RecordedRegistry.TAG;
import static dev.codespire.runtime.k8s.RecordedRegistry.reply;
import static dev.codespire.runtime.k8s.RecordedRegistry.resource;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.ImageDescription;
import dev.codespire.runtime.ImageReadFailure;
import dev.codespire.runtime.ImageReadFailure.Category;
import java.io.IOException;
import java.net.URI;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Where a describe goes and what it trusts: loopback, redirects, and every body checked against its digest. */
class RegistryIntegrityTest {

    private RecordedRegistry registry;

    @BeforeEach
    void startRegistry() throws IOException {
        registry = new RecordedRegistry();
    }

    @AfterEach
    void stopRegistry() {
        registry.stop();
    }

    @Test
    void theLoopbackRuleComparesTheHostExactly() {
        assertTrue(ImageReference.isLoopbackHost("localhost:5000"));
        assertTrue(ImageReference.isLoopbackHost("127.0.0.1:5000"));
        assertTrue(ImageReference.isLoopbackHost("[::1]:5000"));
        assertFalse(ImageReference.isLoopbackHost("127.0.0.1.attacker.example"));
        assertFalse(ImageReference.isLoopbackHost("localhost.attacker.example:5000"));
        assertEquals("https", ImageReference.parse("127.0.0.1.attacker.example/a/b:1").scheme());
        assertEquals("http", ImageReference.parse("127.0.0.1:5000/a/b:1").scheme());
        assertTrue(ImageReference.mayCarryCredential(URI.create("https://auth.acme.example/token")));
        assertFalse(ImageReference.mayCarryCredential(URI.create("http://auth.acme.example/token")));
        assertFalse(ImageReference.mayCarryCredential(URI.create("http://127.0.0.1.attacker.example/token")));
        assertTrue(ImageReference.mayCarryCredential(URI.create("http://127.0.0.1:5000/token")));
    }

    @Test
    void aRedirectedBlobCarriesNoAuthorizationAndNeverReachesAnotherHostWithTheToken() {
        registry.routes.put(BASE + "/blobs/" + CONFIG_DIGEST,
                new Object[] {302, "", null, "http://localhost:" + registry.port() + "/cdn/blob"});

        ImageDescription described = registry.reader(null).describe(registry.image());

        assertEquals("spire-publisher", described.labels().get("org.opencontainers.image.title"));
        synchronized (registry.seen) {
            assertTrue(registry.seen.contains("/cdn/blob|null"), registry.seen.toString());
            assertTrue(registry.seen.stream().noneMatch(request -> request.startsWith("/cdn/") && request.contains("Bearer")),
                    registry.seen.toString());
            assertTrue(registry.hosts.contains("/cdn/blob|localhost:" + registry.port()), registry.hosts.toString());
        }
    }

    @Test
    void aRelativeSecondRedirectResolvesAgainstTheHopBeforeIt() {
        registry.routes.put(BASE + "/blobs/" + CONFIG_DIGEST,
                new Object[] {302, "", null, "http://localhost:" + registry.port() + "/cdn/hop1"});
        registry.override("/cdn/hop1", exchange -> {
            exchange.getResponseHeaders().add("Location", "hop2");
            reply(exchange, 302, "", null);
        });

        ImageDescription described = registry.reader(null).describe(registry.image());

        assertEquals("spire-publisher", described.labels().get("org.opencontainers.image.title"));
        synchronized (registry.seen) {
            assertTrue(registry.hosts.contains("/cdn/hop2|localhost:" + registry.port()), registry.hosts.toString());
        }
    }

    @Test
    void aRedirectFromHttpsToPlainHttpIsRefused() {
        URI registryUri = URI.create("https://registry.acme.example/v2/a/b/blobs/sha256:00");

        ImageReadFailure failure = assertThrows(ImageReadFailure.class,
                () -> RegistrySession.nextHop(registryUri, "http://cdn.acme.example/b?TEST-secret", 302));
        assertEquals(Category.REDIRECT, failure.category());
        assertEquals(302, failure.status());
        assertEquals(URI.create("https://cdn.acme.example/x/c"),
                RegistrySession.nextHop(URI.create("https://cdn.acme.example/x/b"), "c", 302));
    }

    @Test
    void aConfigThatIsNotTheOneItsDigestNamesIsRefused() {
        registry.routes.put(BASE + "/blobs/" + CONFIG_DIGEST,
                new Object[] {200, resource("amd64-config.json").replace("spire-publisher", "spire-tampered"), null});

        ImageReadFailure refused = assertThrows(ImageReadFailure.class,
                () -> registry.reader(null).describe(registry.image()));

        assertEquals(Category.DIGEST, refused.category());
        assertEquals(200, refused.status());
    }

    @Test
    void aPlatformManifestThatIsNotTheOneItsDigestNamesIsRefused() {
        registry.routes.put(BASE + "/manifests/" + registry.amd64Digest,
                new Object[] {200, resource("amd64-manifest.json") + " ", registry.amd64Digest});

        ImageReadFailure refused = assertThrows(ImageReadFailure.class,
                () -> registry.reader(null).describe(registry.image()));

        assertEquals(Category.DIGEST, refused.category());
        assertEquals(200, refused.status());
    }

    @Test
    void aDigestHeaderThatDoesNotMatchTheBodyIsRefused() {
        registry.routes.put(BASE + "/manifests/" + TAG,
                new Object[] {200, resource("index.json"), registry.amd64Digest});

        ImageReadFailure refused = assertThrows(ImageReadFailure.class,
                () -> registry.reader(null).describe(registry.image()));

        assertEquals(Category.DIGEST, refused.category());
        assertEquals(200, refused.status());
    }

    @Test
    void aMissingDigestHeaderPinsTheSha256OfTheBody() {
        String body = resource("amd64-manifest.json");
        registry.routes.put(BASE + "/manifests/" + TAG, new Object[] {200, body, null});

        assertEquals(registry.host + "/" + REPOSITORY + "@" + RecordedRegistry.sha256(body),
                registry.reader(null).describe(registry.image()).pinned());
    }

    @Test
    void aDigestReferenceIsReturnedAsIs() {
        String pinnedImage = registry.host + "/" + REPOSITORY + "@" + registry.amd64Digest;

        ImageDescription described = registry.reader(null).describe(pinnedImage);

        assertEquals(pinnedImage, described.pinned());
        assertEquals("spire-publisher", described.labels().get("org.opencontainers.image.title"));
    }

    @Test
    void aDigestReferenceWhoseManifestIsAnotherIsRefused() {
        String pinnedImage = registry.host + "/" + REPOSITORY + "@" + registry.amd64Digest;
        registry.routes.put(BASE + "/manifests/" + registry.amd64Digest,
                new Object[] {200, resource("amd64-manifest.json") + " ", null});

        ImageReadFailure failure = assertThrows(ImageReadFailure.class,
                () -> registry.reader(null).describe(pinnedImage));
        assertEquals(Category.DIGEST, failure.category());
    }
}
