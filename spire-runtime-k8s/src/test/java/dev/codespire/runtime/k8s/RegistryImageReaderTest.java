package dev.codespire.runtime.k8s;

import static dev.codespire.runtime.k8s.RecordedRegistry.BASE;
import static dev.codespire.runtime.k8s.RecordedRegistry.REPOSITORY;
import static dev.codespire.runtime.k8s.RecordedRegistry.TAG;
import static dev.codespire.runtime.k8s.RecordedRegistry.reply;
import static dev.codespire.runtime.k8s.RecordedRegistry.resource;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.ImageDescription;
import dev.codespire.runtime.RegistryCredential;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What a describe reads and whom it sends what, against {@link RecordedRegistry}. */
class RegistryImageReaderTest {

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
    void labelsAndPinComeFromTheRecordedIndex() {
        ImageDescription described = registry.reader(null).describe(registry.image());

        assertEquals("spire-publisher", described.labels().get("org.opencontainers.image.title"));
        assertEquals(registry.host + "/" + REPOSITORY + "@" + registry.indexDigest, described.pinned());
    }

    @Test
    void thePinIsTheIndexDigestNotThePlatformManifests() {
        String pinned = registry.reader(null).describe(registry.image()).pinned();

        assertTrue(pinned.endsWith("@" + registry.indexDigest), pinned);
        assertFalse(pinned.contains(registry.amd64Digest), pinned);
    }

    @Test
    void aSingleManifestImageWorksToo() {
        registry.routes.put(BASE + "/manifests/" + TAG,
                new Object[] {200, resource("amd64-manifest.json"), registry.amd64Digest});

        ImageDescription described = registry.reader(null).describe(registry.image());

        assertEquals(registry.host + "/" + REPOSITORY + "@" + registry.amd64Digest, described.pinned());
        assertEquals("spire-publisher", described.labels().get("org.opencontainers.image.title"));
    }

    @Test
    void anAnonymousTokenIsFetchedOnAChallenge() {
        registry.reader(null).describe(registry.image());

        synchronized (registry.seen) {
            assertTrue(registry.seen.contains(BASE + "/manifests/" + TAG + "|null"), registry.seen.toString());
            assertTrue(registry.seen.contains("/token|null"), registry.seen.toString());
            assertTrue(registry.seen.contains(BASE + "/manifests/" + TAG + "|Bearer TEST-token"), registry.seen.toString());
        }
    }

    @Test
    void aCredentialIsSentOnlyToTheTokenRealm() {
        registry.reader(new RegistryCredential(registry.host, "test-user", "TEST-secret")).describe(registry.image());

        String basic = "Basic " + Base64.getEncoder().encodeToString("test-user:TEST-secret".getBytes(StandardCharsets.UTF_8));
        synchronized (registry.seen) {
            assertTrue(registry.seen.contains("/token|" + basic), registry.seen.toString());
            for (String request : registry.seen) {
                if (!request.startsWith("/token")) {
                    assertFalse(request.contains("Basic"), request);
                }
            }
        }
    }

    @Test
    void aCredentialForAnotherRegistryIsNotSent() {
        registry.reader(new RegistryCredential("registry.acme.example", "test-user", "TEST-secret"))
                .describe(registry.image());

        synchronized (registry.seen) {
            assertTrue(registry.seen.contains("/token|null"), registry.seen.toString());
            assertTrue(registry.seen.stream().noneMatch(request -> request.contains("Basic")), registry.seen.toString());
        }
    }

    @Test
    void aCredentialIsNeverSentToAPlainHttpRealmThatIsNotLoopback() {
        registry.realmBase = "http://127.0.0.1.attacker.example:1";

        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> registry.reader(new RegistryCredential(registry.host, "test-user", "TEST-secret"))
                        .describe(registry.image()));

        assertTrue(refused.getMessage().contains(REPOSITORY), refused.getMessage());
        assertFalse(refused.getMessage().contains("TEST-secret"), refused.getMessage());
        synchronized (registry.seen) {
            assertTrue(registry.seen.stream().noneMatch(request -> request.contains("Basic")), registry.seen.toString());
        }
    }

    @Test
    void aMissingTagThrowsAndNamesTheImageNotTheReply() {
        String missing = registry.host + "/" + REPOSITORY + ":9.9.9";

        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> registry.reader(null).describe(missing));

        assertTrue(refused.getMessage().contains(REPOSITORY + ":9.9.9"), refused.getMessage());
        assertFalse(refused.getMessage().contains("SECRET-BODY-TEXT"), refused.getMessage());
    }

    @Test
    void anImageWithNoLabelsAnswersAnEmptyMap() {
        String config = "{\"config\":{}}";
        String manifest = resource("amd64-manifest.json").replace(RecordedRegistry.CONFIG_DIGEST,
                RecordedRegistry.sha256(config));
        registry.routes.put(BASE + "/manifests/" + TAG, new Object[] {200, manifest, null});
        registry.routes.put(BASE + "/blobs/" + RecordedRegistry.sha256(config), new Object[] {200, config, null});

        ImageDescription described = registry.reader(null).describe(registry.image());

        assertTrue(described.labels().isEmpty());
        assertNull(described.labels().get("org.opencontainers.image.title"));
    }

    @Test
    void aTagOfLatestOrNoTagIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> registry.reader(null).describe(registry.host + "/" + REPOSITORY + ":latest"));
        assertThrows(IllegalArgumentException.class, () -> registry.reader(null).describe(registry.host + "/" + REPOSITORY));
        synchronized (registry.seen) {
            assertTrue(registry.seen.isEmpty(), registry.seen.toString());
        }
    }

    @Test
    void aManifestOverTheLimitFailsNamingTheImageNotTheBody() {
        registry.routes.put(BASE + "/manifests/" + TAG, new Object[] {200, "SECRET-BODY-TEXT".repeat(300_000), null});

        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> registry.reader(null).describe(registry.image()));

        assertTrue(refused.getMessage().contains(REPOSITORY + ":" + TAG), refused.getMessage());
        assertFalse(refused.getMessage().contains("SECRET-BODY-TEXT"), refused.getMessage());
    }

    @Test
    void aTokenReplyOverTheLimitFailsNamingTheImage() {
        // 64 KiB is the cap of a token reply; this one is a valid JSON document a little over it.
        String huge = "{\"token\":\"" + "A".repeat(70 * 1024) + "\"}";
        registry.override("/token", exchange -> reply(exchange, 200, huge, null));

        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> registry.reader(null).describe(registry.image()));

        assertTrue(refused.getMessage().contains(REPOSITORY + ":" + TAG), refused.getMessage());
        assertFalse(refused.getMessage().contains("AAAA"), refused.getMessage());
    }

    @Test
    void aMalformedTokenReplyReachesNoMessageAndNoCause() {
        // Jackson's message quotes the input ("Unrecognized token ..."), so a cause carrying it leaks the reply.
        registry.override("/token", exchange -> reply(exchange, 200, "SECRETTOKENTEXT not json", null));

        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> registry.reader(null).describe(registry.image()));

        assertTrue(refused.getMessage().contains(REPOSITORY), refused.getMessage());
        for (Throwable link = refused; link != null; link = link.getCause()) {
            String text = String.valueOf(link.getMessage());
            assertFalse(text.contains("SECRETTOKENTEXT"), link.getClass().getName() + ": " + text);
        }
    }

    @Test
    void aSlowRegistryHitsTheDeadlineAndTheMessageNamesTheImage() {
        registry.manifestDelayMillis = 3000;
        RegistryImageReader impatient = new RegistryImageReader(HttpClient.newHttpClient(), null, Duration.ofMillis(500));

        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> impatient.describe(registry.image()));

        assertTrue(refused.getMessage().contains(REPOSITORY + ":" + TAG), refused.getMessage());
    }
}
