package dev.codespire.imagestore;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;

/**
 * Finds out whether a login can save an image and read it back, with an image of a few bytes. Each one is unique: an image
 * of an earlier test would hide a refused write, and another test at the same time would delete this one.
 */
final class RegistryProbe {

    static final String IMAGE = "spire-check-test";

    private final RegistryRepository repository;

    RegistryProbe(RegistryRepository repository) {
        this.repository = repository;
    }

    void run() {
        byte[] tar = tar(UUID.randomUUID().toString());
        byte[] layer = gzip(tar);
        byte[] config = ("{\"created\":\"1970-01-01T00:00:00Z\",\"architecture\":\"amd64\",\"os\":\"linux\",\"config\":{},"
                + "\"rootfs\":{\"type\":\"layers\",\"diff_ids\":[\"" + Digests.of(tar) + "\"]}}")
                .getBytes(StandardCharsets.UTF_8);
        byte[] manifest = ("{\"schemaVersion\":2,\"mediaType\":\"" + MediaTypes.MANIFEST + "\",\"config\":"
                + descriptor(MediaTypes.CONFIG, config) + ",\"layers\":[" + descriptor(MediaTypes.LAYER, layer) + "]}")
                .getBytes(StandardCharsets.UTF_8);
        String name = Digests.of(manifest);
        repository.upload(layer);
        repository.upload(config);
        repository.putManifest(name, MediaTypes.MANIFEST, manifest);
        try {
            requireKept(manifest, layer);
        } finally {
            remove(List.of("manifests/" + name, "blobs/" + Digests.of(config), "blobs/" + Digests.of(layer)));
        }
    }

    private void requireKept(byte[] manifest, byte[] layer) {
        try {
            if (Arrays.equals(manifest, repository.manifest(Digests.of(manifest)))
                    && Arrays.equals(layer, repository.config(Digests.of(layer)))) {
                return;
            }
        } catch (ImageStoreException failed) {
            if (failed.fault() != ImageStoreFault.BLOCK_MISSING) {
                throw failed;
            }
        }
        throw new ImageStoreException(ImageStoreFault.REFUSED_WRITE);
    }

    /** The manifest first: a registry keeps a blob that a manifest names. */
    private void remove(List<String> paths) {
        for (String path : paths) {
            try {
                repository.delete(path);
            } catch (ImageStoreException refused) {
                // What stays is a few bytes, and says nothing about whether images can be saved.
            }
        }
    }

    private static String descriptor(String mediaType, byte[] content) {
        return "{\"mediaType\":\"" + mediaType + "\",\"digest\":\"" + Digests.of(content) + "\",\"size\":" + content.length
                + "}";
    }

    private static byte[] tar(String content) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try {
            TarWriter tar = new TarWriter(bytes);
            tar.file("test", content.getBytes(StandardCharsets.UTF_8));
            tar.end();
        } catch (IOException e) {
            throw new UncheckedIOException("memory can always be written", e);
        }
        return bytes.toByteArray();
    }

    private static byte[] gzip(byte[] content) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(bytes)) {
            gzip.write(content);
        } catch (IOException e) {
            throw new UncheckedIOException("memory can always be written", e);
        }
        return bytes.toByteArray();
    }
}
