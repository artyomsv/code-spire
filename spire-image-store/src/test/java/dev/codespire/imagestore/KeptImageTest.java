package dev.codespire.imagestore;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.Stream;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** An image that a registry has already, whole or in part. */
class KeptImageTest extends SmallImage {

    @Test
    void anImageThatIsThereIsNotSentAgain() {
        hasAll();

        String name = store.save(composed, login(), GO_ON);

        assertEquals(TestNetwork.REGISTRY + ":" + registry.httpsPort() + "/team/spire-check@" + composed.digest(), name);
        assertEquals(Stream.of("manifests/" + composed.digest(), "manifests/" + platformManifest(),
                        "blobs/" + configBlob(), "blobs/" + layer(0), "blobs/" + layer(1), "manifests/" + composed.tag())
                .map(part -> "HEAD " + REPOSITORY + part).toList(), asked(registry));
    }

    /** Without its tag the image is what a clean-up of the registry takes. */
    @Test
    void aTagThatWasNotWrittenIsWrittenByTheNextSave() {
        registry.stubFor(put(urlEqualTo(REPOSITORY + "manifests/" + composed.tag())).willReturn(refusal(500)));
        assertEquals(ImageStoreFault.UNREACHABLE, saveFails());
        takesEverything(null);
        hasAll();
        hasLost("manifests/" + composed.tag());

        store.save(composed, login(), GO_ON);

        assertEquals(List.of("PUT " + REPOSITORY + "manifests/" + composed.tag()), writes());
        assertArrayEquals(composed.index(), requests(registry).getLast().getBody());
    }

    @Test
    void anImageThatLostAPlatformIsWrittenAgain() {
        hasAll();
        hasLost("manifests/" + platformManifest());

        store.save(composed, login(), GO_ON);

        assertEquals(List.of("PUT " + REPOSITORY + "manifests/" + platformManifest(),
                "PUT " + REPOSITORY + "manifests/" + composed.digest()), manifestPuts());
    }

    @Test
    void aConfigThatWasLostIsWrittenAgain() {
        hasAll();
        hasLost("blobs/" + configBlob());

        store.save(composed, login(), GO_ON);

        assertEquals(1, puts(configBlob()).size());
        assertEquals(List.of(), puts(layer(0)));
    }

    @Test
    void aLayerThatWasLostIsCopiedAgain() {
        hasAll();
        hasLost("blobs/" + layer(1));

        store.save(composed, login(), GO_ON);

        assertEquals(1, puts(layer(1)).size());
        assertEquals(List.of(), puts(layer(0)));
    }

    /** A clean-up keeps the image that a tag names, and that would be the other one. */
    @Test
    void aTagThatNamesAnotherImageIsSetBack() {
        hasAll();
        hasTag("sha256:" + "0".repeat(64));

        store.save(composed, login(), GO_ON);

        assertEquals(List.of("PUT " + REPOSITORY + "manifests/" + composed.tag()), writes());
    }

    @Test
    void aTagWhoseImageIsNotReportedIsWrittenAgain() {
        hasAll();
        has(composed.tag());

        store.save(composed, login(), GO_ON);

        assertEquals(List.of("PUT " + REPOSITORY + "manifests/" + composed.tag()), writes());
    }

    /** The registry has the image and its tag, says no digest, and lets nobody write a tag twice. */
    @Test
    void aFixedTagThatHoldsThisImageIsNoFault() {
        hasAFixedTagWith(composed.index());

        String name = store.save(composed, login(), GO_ON);

        assertEquals(TestNetwork.REGISTRY + ":" + registry.httpsPort() + "/team/spire-check@" + composed.digest(), name);
    }

    @Test
    void aFixedTagThatHoldsAnotherImageIsARefusedWrite() {
        hasAFixedTagWith("{\"TEST\":\"another image\"}".getBytes(StandardCharsets.UTF_8));

        assertEquals(ImageStoreFault.REFUSED_WRITE, saveFails());
    }

    private void hasAFixedTagWith(byte[] manifest) {
        hasAll();
        has(composed.tag());
        registry.stubFor(put(urlEqualTo(REPOSITORY + "manifests/" + composed.tag())).willReturn(refusal(409)));
        registry.stubFor(get(urlEqualTo(REPOSITORY + "manifests/" + composed.tag()))
                .willReturn(aResponse().withStatus(200).withBody(manifest)));
    }
}
