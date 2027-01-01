package dev.codespire.imagestore;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ImageArchiveTest extends SmallImage {

    @Test
    void anArchiveHoldsOnePlatformInBothForms() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        store.writeArchive(composed, "linux", "amd64", out);
        Map<String, byte[]> files = TarReader.files(out.toByteArray());

        Platform platform = composed.platforms().getFirst();
        List<String> blobs = Stream.of(Digests.of(platform.manifest()), Digests.of(platform.config()), layer(0), layer(1))
                .map(digest -> "blobs/sha256/" + digest.substring(7)).toList();
        assertEquals(Stream.concat(Stream.of("oci-layout", "index.json", "manifest.json", "blobs/", "blobs/sha256/"),
                blobs.stream()).toList(), List.copyOf(files.keySet()));
        assertArrayEquals(platform.manifest(), files.get(blobs.get(0)));
        assertArrayEquals(platform.config(), files.get(blobs.get(1)));
        assertArrayEquals(published.blobs.get(layer(0)).content(), files.get(blobs.get(2)));
        assertArrayEquals(published.blobs.get(layer(1)).content(), files.get(blobs.get(3)));
        String tag = image.key().substring(0, 40);
        assertEquals("[{\"Config\":\"" + blobs.get(1) + "\",\"RepoTags\":[\"spire-check:" + tag + "\"],\"Layers\":[\""
                + blobs.get(2) + "\",\"" + blobs.get(3) + "\"]}]",
                new String(files.get("manifest.json"), StandardCharsets.UTF_8));
        assertEquals("docker.io/library/spire-check:" + tag, Published.json(files.get("index.json")).path("manifests")
                .get(0).path("annotations").path("io.containerd.image.name").asText());
    }

    /** A daemon can have another image under the name, and that one must not pass for this one. */
    @Test
    void anImageOfADaemonIsKnownByItsIdAndItsPlatform() {
        Platform platform = composed.platforms().getFirst();
        assertEquals("spire-check:" + image.key().substring(0, 40), composed.localName());
        for (byte[] document : List.of(platform.config(), platform.manifest())) {
            assertTrue(composed.isLoadedAs(Digests.of(document), "linux", "amd64"));
            assertFalse(composed.isLoadedAs(Digests.of(document), "linux", "arm64"));
        }
        assertFalse(composed.isLoadedAs("sha256:" + "0".repeat(64), "linux", "amd64"));
    }

    @Test
    void anArchiveForAnotherProcessorIsBlockMissing() {
        assertEquals(ImageStoreFault.BLOCK_MISSING,
                fault(() -> store.writeArchive(composed, "linux", "arm64", OutputStream.nullOutputStream())));
    }

    /** The daemon closed the connection, for example. That says nothing about a registry. */
    @Test
    void aFailureOfTheReceiverOfAnArchiveIsItsOwn() {
        ByteArrayOutputStream whole = new ByteArrayOutputStream();
        store.writeArchive(composed, "linux", "amd64", whole);
        // The last place with its name is the header of the layer. Its bytes begin 512 later.
        int insideTheLayer = whole.toString(StandardCharsets.ISO_8859_1).lastIndexOf(layer(0).substring(7)) + 512 + 10;
        OutputStream closed = new OutputStream() {

            private int left = insideTheLayer;

            @Override
            public void write(int value) throws IOException {
                if (--left < 0) {
                    throw new IOException("TEST closed");
                }
            }
        };

        UncheckedIOException failed = assertThrows(UncheckedIOException.class,
                () -> store.writeArchive(composed, "linux", "amd64", closed));
        assertEquals("TEST closed", failed.getCause().getMessage());
    }
}
