package dev.codespire.imagestore;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.OutputStream;
import java.util.HashSet;
import java.util.Set;

/**
 * One platform of an image as a tar for {@code docker load}. It has both forms that a daemon may look for: an OCI layout,
 * and the older {@code manifest.json}. Both point to the same files.
 */
final class ImageArchive {

    private static final String BLOBS = "blobs/sha256/";

    private static final ObjectMapper JSON = new ObjectMapper();

    private final PublishedImages published;

    ImageArchive(PublishedImages published) {
        this.published = published;
    }

    /** @param name the name without its tag, which the image has in the daemon */
    void write(String name, String tag, Platform platform, OutputStream out) throws IOException {
        byte[] manifest = platform.manifest();
        byte[] config = platform.config();
        TarWriter tar = new TarWriter(out);
        tar.file("oci-layout", JSON.writeValueAsBytes(JSON.createObjectNode().put("imageLayoutVersion", "1.0.0")));
        tar.file("index.json", index(name, tag, platform, manifest));
        tar.file("manifest.json", dockerManifest(name + ":" + tag, config, platform));
        tar.folder("blobs/");
        tar.folder(BLOBS);
        tar.file(file(Digests.of(manifest)), manifest);
        tar.file(file(Digests.of(config)), config);
        Set<String> written = new HashSet<>();
        for (Layer layer : platform.layers()) {
            if (written.add(layer.digest())) {
                tar.file(file(layer.digest()), layer.size(), target -> published.write(layer, target));
            }
        }
        tar.end();
    }

    private static byte[] index(String name, String tag, Platform platform, byte[] manifest) throws IOException {
        ObjectNode root = JSON.createObjectNode();
        root.put("schemaVersion", 2).put("mediaType", MediaTypes.INDEX);
        ObjectNode entry = root.putArray("manifests").addObject();
        entry.put("mediaType", MediaTypes.MANIFEST).put("digest", Digests.of(manifest)).put("size", manifest.length);
        entry.putObject("platform").put("architecture", platform.arch()).put("os", platform.os());
        // The containerd store of a daemon takes the image's name from the first, a plain OCI reader from the second.
        entry.putObject("annotations")
                .put("io.containerd.image.name", "docker.io/library/" + name + ":" + tag)
                .put("org.opencontainers.image.ref.name", tag);
        return JSON.writeValueAsBytes(root);
    }

    private static byte[] dockerManifest(String tagged, byte[] config, Platform platform) throws IOException {
        ArrayNode root = JSON.createArrayNode();
        ObjectNode image = root.addObject();
        image.put("Config", file(Digests.of(config)));
        image.putArray("RepoTags").add(tagged);
        ArrayNode layers = image.putArray("Layers");
        platform.layers().forEach(layer -> layers.add(file(layer.digest())));
        return JSON.writeValueAsBytes(root);
    }

    private static String file(String digest) {
        return BLOBS + digest.substring(digest.indexOf(':') + 1);
    }
}
