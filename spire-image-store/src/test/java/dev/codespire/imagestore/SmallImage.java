package dev.codespire.imagestore;

import com.github.tomakehurst.wiremock.common.Gzip;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import dev.codespire.contract.work.CheckImage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.head;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A store, and an image of two layers for one processor, which is made and not saved yet. */
abstract class SmallImage extends StandInRegistries {

    static final BooleanSupplier GO_ON = () -> true;

    Published published;

    CheckImage image;

    ImageStore store;

    ComposedImage composed;

    @BeforeEach
    void compose() {
        published = published();
        image = published.small();
        serve(published);
        store = new ImageStore(TestNetwork::client);
        composed = store.compose(image);
    }

    @AfterEach
    void closeStore() {
        store.close();
    }

    /** The registry has the whole image already. */
    void hasAll() {
        has(composed.digest(), platformManifest());
        hasTag(composed.digest());
        for (String blob : List.of(configBlob(), layer(0), layer(1))) {
            registry.stubFor(head(urlEqualTo(REPOSITORY + "blobs/" + blob)).willReturn(aResponse().withStatus(200)));
        }
    }

    /** @param digest the image that the tag names */
    void hasTag(String digest) {
        registry.stubFor(head(urlEqualTo(REPOSITORY + "manifests/" + composed.tag()))
                .willReturn(aResponse().withStatus(200).withHeader("Docker-Content-Digest", digest)));
    }

    /** @param path below the repository */
    void hasLost(String path) {
        registry.stubFor(head(urlEqualTo(REPOSITORY + path)).willReturn(aResponse().withStatus(404)));
    }

    String configBlob() {
        return Digests.of(composed.platforms().getFirst().config());
    }

    /**
     * WireMock keeps a body that begins like gzip unpacked. So the content is compared unpacked, and the length is that of
     * the packed bytes on the wire. {@link EarlyRefusalTest} compares the bytes of an upload themselves.
     */
    void assertIsLayer(String digest, LoggedRequest request) {
        byte[] layer = published.blobs.get(digest).content();
        assertTrue(request.getUrl().endsWith("digest=" + encoded(digest)), request.getUrl());
        assertEquals(String.valueOf(layer.length), request.getHeader("Content-Length"));
        assertArrayEquals(Gzip.unGzip(layer), request.getBody());
    }

    /** The registry has these documents already. */
    void has(String... documents) {
        for (String document : documents) {
            registry.stubFor(head(urlEqualTo(REPOSITORY + "manifests/" + document))
                    .willReturn(aResponse().withStatus(200)));
        }
    }

    String platformManifest() {
        return Digests.of(composed.platforms().getFirst().manifest());
    }

    List<String> writes() {
        return asked(registry).stream().filter(request -> !request.startsWith("HEAD ")).toList();
    }

    String layer(int index) {
        return composed.platforms().getFirst().layers().get(index).digest();
    }

    List<LoggedRequest> puts(String digest) {
        return requests(registry).stream().filter(request -> request.getMethod().getName().equals("PUT")
                && request.getUrl().endsWith("digest=" + encoded(digest))).toList();
    }

    List<String> manifestPuts() {
        return asked(registry).stream().filter(request -> request.startsWith("PUT " + REPOSITORY + "manifests/")).toList();
    }

    static String encoded(String digest) {
        return digest.replace(":", "%3A");
    }

    static BooleanSupplier allows(int questions) {
        AtomicInteger asked = new AtomicInteger();
        return () -> asked.incrementAndGet() <= questions;
    }

    static ImageStoreFault fault(Runnable call) {
        return assertThrows(ImageStoreException.class, call::run).fault();
    }

    ImageStoreFault saveFails() {
        return saveFails(GO_ON);
    }

    ImageStoreFault saveFails(BooleanSupplier mayContinue) {
        return fault(() -> store.save(composed, login(), mayContinue));
    }
}
