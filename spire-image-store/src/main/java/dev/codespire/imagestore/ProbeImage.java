package dev.codespire.imagestore;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;

/** An image of a few bytes with the four kinds of parts that a check image has. */
record ProbeImage(byte[] layer, byte[] config, byte[] manifest, byte[] index) {

    /**
     * Each one is unique down to its layer: an image of an earlier test would hide a refused write, and another test at the
     * same time would delete this one. So its removal takes nothing that anybody else has, either.
     */
    static ProbeImage unique() {
        byte[] tar = tar(UUID.randomUUID().toString());
        byte[] layer = gzip(tar);
        byte[] config = bytes("{\"created\":\"1970-01-01T00:00:00Z\",\"architecture\":\"amd64\",\"os\":\"linux\","
                + "\"config\":{},\"rootfs\":{\"type\":\"layers\",\"diff_ids\":[\"" + Digests.of(tar) + "\"]}}");
        byte[] manifest = bytes("{\"schemaVersion\":2,\"mediaType\":\"" + MediaTypes.MANIFEST + "\",\"config\":{"
                + descriptor(MediaTypes.CONFIG, config) + "},\"layers\":[{" + descriptor(MediaTypes.LAYER, layer) + "}]}");
        byte[] index = bytes("{\"schemaVersion\":2,\"mediaType\":\"" + MediaTypes.INDEX + "\",\"manifests\":[{"
                + descriptor(MediaTypes.MANIFEST, manifest)
                + ",\"platform\":{\"architecture\":\"amd64\",\"os\":\"linux\"}}]}");
        return new ProbeImage(layer, config, manifest, index);
    }

    /**
     * In the form of a check image's tag, because a registry can have a rule for tags. It comes from the digest of this index,
     * which is unique. The tag of a check image comes from the digest of a list of parts, and that is no index. So the two are
     * equal only when two different texts have the same first 160 bits of SHA-256.
     */
    String tag() {
        return ComposedImage.tagOf(Digests.of(index).substring("sha256:".length()));
    }

    private static String descriptor(String mediaType, byte[] content) {
        return "\"mediaType\":\"" + mediaType + "\",\"digest\":\"" + Digests.of(content) + "\",\"size\":"
                + content.length;
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] tar(String content) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try {
            TarWriter tar = new TarWriter(bytes);
            tar.file("test", bytes(content));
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
