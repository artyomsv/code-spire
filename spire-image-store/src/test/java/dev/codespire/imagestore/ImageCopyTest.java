package dev.codespire.imagestore;

import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import dev.codespire.contract.work.CheckImage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.head;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a save sends, in which order, and what ends it. */
class ImageCopyTest extends SmallImage {

    /** A document that names something the registry does not have yet is refused by many registries. */
    @Test
    void everythingIsWrittenBeforeWhatPointsToIt() {
        store.save(composed, login(), GO_ON);

        Platform platform = composed.platforms().getFirst();
        String upload = "PUT /upload/TEST?state=TEST&digest=";
        assertEquals(List.of(
                upload + encoded(layer(0)),
                upload + encoded(layer(1)),
                upload + encoded(Digests.of(platform.config())),
                "PUT " + REPOSITORY + "manifests/" + Digests.of(platform.manifest()),
                "PUT " + REPOSITORY + "manifests/" + composed.digest(),
                "PUT " + REPOSITORY + "manifests/" + image.key().substring(0, 40)),
                asked(registry).stream().filter(request -> request.startsWith("PUT")).toList());
    }

    @Test
    void theRegistryGetsTheSameBytesAndTheirKind() {
        store.save(composed, login(), GO_ON);

        List<LoggedRequest> puts = requests(registry).stream()
                .filter(request -> request.getMethod().getName().equals("PUT")).toList();
        assertIsLayer(layer(0), puts.get(0));
        assertIsLayer(layer(1), puts.get(1));
        assertArrayEquals(composed.platforms().getFirst().config(), puts.get(2).getBody());
        assertArrayEquals(composed.platforms().getFirst().manifest(), puts.get(3).getBody());
        assertEquals("application/vnd.oci.image.manifest.v1+json", puts.get(3).getHeader("Content-Type"));
        assertArrayEquals(composed.index(), puts.get(4).getBody());
        assertEquals("application/vnd.oci.image.index.v1+json", puts.get(4).getHeader("Content-Type"));
    }

    @Test
    void onlyMissingLayersAreCopied() {
        registry.stubFor(head(urlEqualTo(REPOSITORY + "blobs/" + layer(0))).willReturn(aResponse().withStatus(200)));

        store.save(composed, login(), GO_ON);

        assertEquals(List.of(), puts(layer(0)));
        assertEquals(1, puts(layer(1)).size());
        source.verify(0, getRequestedFor(
                sourceBlob(published, layer(0))));
    }

    @Test
    void aStoppedCallerEndsTheCopyBetweenTwoLayers() {
        assertEquals(ImageStoreFault.STOPPED, saveFails(allows(2)));

        assertEquals(1, puts(layer(0)).size());
        assertEquals(List.of(), puts(layer(1)));
        assertEquals(List.of(), manifestPuts());
    }

    /** One layer can take many minutes. The questions are: the start, the first layer, and one for each mebibyte. */
    @Test
    void aStoppedCallerDoesNotWaitForALargeLayer() {
        published.layerBytes = 3 * 1024 * 1024;
        CheckImage large = published.small();
        serve(published);
        ComposedImage largeOne = store.compose(large);

        assertEquals(ImageStoreFault.STOPPED, fault(() -> store.save(largeOne, login(), allows(3))));

        String next = largeOne.platforms().getFirst().layers().getLast().digest();
        assertFalse(asked(registry).contains("HEAD " + REPOSITORY + "blobs/" + next), asked(registry).toString());
    }

    /** The questions are: the start, two layers, a config, a manifest, the index, the tag. */
    @ParameterizedTest
    @ValueSource(ints = {4, 5, 6})
    void aStoppedCallerWritesNoFurtherManifest(int questions) {
        assertEquals(ImageStoreFault.STOPPED, saveFails(allows(questions)));

        assertEquals(questions - 4, manifestPuts().size());
    }

    @Test
    void anInterruptedCallerIsStopped() {
        Thread.currentThread().interrupt();
        ImageStoreFault fault = saveFails();

        assertTrue(Thread.interrupted());
        assertEquals(ImageStoreFault.STOPPED, fault);
        assertEquals(List.of(), asked(registry));
    }

    /** The registry would find it too, but only one that checks. */
    @Test
    void aLayerThatIsNotTheBoundBytesIsNeverSentWhole() {
        byte[] other = published.blobs.get(layer(0)).content().clone();
        other[other.length - 1] ^= 1;
        source.stubFor(get(sourceBlob(published, layer(0))).willReturn(aResponse().withStatus(200).withBody(other)));

        assertEquals(ImageStoreFault.BLOCK_CHANGED, saveFails());
        assertEquals(List.of(), manifestPuts());
    }

    @Test
    void aRegistryThatRefusesTheWriteIsNamed() {
        registry.stubFor(post(anyUrl()).willReturn(refusal(403)));
        assertEquals(ImageStoreFault.REFUSED_WRITE, saveFails());

        registry.stubFor(post(anyUrl()).willReturn(refusal(500)));
        assertEquals(ImageStoreFault.UNREACHABLE, saveFails());
    }

    @Test
    void aPartThatAStrangerCannotReadIsBlockMissing() {
        CheckImage other = published.javaAndMaven();
        serve(published);
        String base = "/v2/team/base/manifests/" + Published.digestOf(other.base());
        for (int status : new int[] {404, 403}) {
            source.stubFor(get(urlEqualTo(base)).willReturn(refusal(status)));
            assertEquals(ImageStoreFault.BLOCK_MISSING, fault(() -> store.compose(other)), "status " + status);
        }

        source.stubFor(get(urlEqualTo(base)).willReturn(challenge()));
        elsewhere.stubFor(get(tokenPath()).willReturn(refusal(403)));
        assertEquals(ImageStoreFault.BLOCK_MISSING, fault(() -> store.compose(other)), "no token");
    }

    /** The other side is not silent for long enough, so only the limit for the whole request can end it. */
    @Test
    void aRequestThatTakesTooLongIsTimedOut() {
        registry.stubFor(head(anyUrl()).willReturn(aResponse().withStatus(404).withFixedDelay(20_000)));
        RegistryClient.Limits limits = new RegistryClient.Limits(TestNetwork.LIMITS.lookup(), TestNetwork.LIMITS.connect(),
                TestNetwork.LIMITS.silence(), Duration.ofSeconds(1), TestNetwork.LIMITS.layer(),
                TestNetwork.LIMITS.connections());

        long begin = System.nanoTime();
        try (ImageStore hurried = new ImageStore(() -> TestNetwork.client(limits))) {
            assertEquals(ImageStoreFault.TIMED_OUT, fault(() -> hurried.save(composed, login(), GO_ON)));
        }
        assertTrue(Duration.ofNanos(System.nanoTime() - begin).toSeconds() < 15);
    }

    /** With one connection to each host, a copy that takes both from one pool waits for itself. */
    @Test
    void aCopyWithinOneRegistryDoesNotWaitForItsOwnConnection() {
        Published near = new Published(TestNetwork.REGISTRY + ":" + registry.httpsPort());
        CheckImage inTheHouse = near.small();
        serve(registry, near);
        RegistryClient.Limits limits = new RegistryClient.Limits(TestNetwork.LIMITS.lookup(), TestNetwork.LIMITS.connect(),
                TestNetwork.LIMITS.silence(), Duration.ofSeconds(5), TestNetwork.LIMITS.layer(), 1);

        try (ImageStore narrow = new ImageStore(() -> TestNetwork.client(limits))) {
            ComposedImage made = narrow.compose(inTheHouse);

            assertTrue(narrow.save(made, login(), GO_ON).endsWith(made.digest()));
        }
    }
}
