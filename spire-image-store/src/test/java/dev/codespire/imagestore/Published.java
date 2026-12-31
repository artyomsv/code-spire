package dev.codespire.imagestore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.work.CheckImage;
import dev.codespire.contract.work.ToolBlock;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.Collectors;
import java.util.zip.GZIPOutputStream;

/** Small images in the form of the published ones, in memory. Their layers are real: a gzip tar with one file. */
final class Published implements PublishedParts {

    /** @param repository where it is published */
    record Document(String repository, byte[] content) {
    }

    static final List<String> BASE_ENVIRONMENT = List.of("PATH=/usr/bin:/bin", "LANG=C.UTF-8");

    private static final ObjectMapper JSON = new ObjectMapper();

    /** By digest. */
    final Map<String, Document> manifests = new LinkedHashMap<>();

    final Map<String, Document> blobs = new LinkedHashMap<>();

    /** What the next images call their layers. */
    String layerType = MediaTypes.LAYER;

    /** What the next images add to the true size of a document. */
    int addedToSize;

    /** The system that the lists of the next images name. */
    String system = "linux";

    long addedToLayerSize;

    /** How many bytes that gzip cannot make smaller the next layers have. */
    int layerBytes;

    /** How many notes of a builder the next images have. A note is in the list of an image and has no platform. */
    int notes;

    int reads;

    private final String host;

    Published(String host) {
        this.host = host;
    }

    /** Publishes an image and gives its name by digest. */
    String image(String repository, int layers, List<String> environment, String... arches) {
        List<String> entries = new ArrayList<>();
        for (String arch : arches) {
            List<String> descriptors = new ArrayList<>();
            List<String> diffIds = new ArrayList<>();
            for (int i = 0; i < layers; i++) {
                byte[] tar = tar(repository + "-" + i, bytes(repository + " " + i + " for " + arch));
                byte[] layer = gzip(tar);
                descriptors.add(descriptor(layerType, layer, addedToLayerSize, ""));
                diffIds.add(quoted(Digests.of(tar)));
                blobs.put(Digests.of(layer), new Document(repository, layer));
            }
            byte[] config = bytes("{\"os\":\"linux\",\"architecture\":\"" + arch + "\",\"config\":{\"Env\":["
                    + environment.stream().map(Published::quoted).collect(Collectors.joining(","))
                    + "]},\"rootfs\":{\"type\":\"layers\",\"diff_ids\":[" + String.join(",", diffIds) + "]}}");
            blobs.put(Digests.of(config), new Document(repository, config));
            byte[] manifest = bytes("{\"schemaVersion\":2,\"mediaType\":\"" + MediaTypes.MANIFEST + "\",\"config\":"
                    + descriptor(MediaTypes.CONFIG, config, addedToSize, "") + ",\"layers\":["
                    + String.join(",", descriptors) + "]}");
            manifests.put(Digests.of(manifest), new Document(repository, manifest));
            entries.add(descriptor(MediaTypes.MANIFEST, manifest, addedToSize,
                    ",\"platform\":{\"os\":\"" + system + "\",\"architecture\":\"" + arch + "\"}"));
        }
        for (int i = 0; i < notes; i++) {
            entries.add(descriptor(MediaTypes.MANIFEST, bytes("TEST note " + i), 0,
                    ",\"platform\":{\"os\":\"unknown\",\"architecture\":\"unknown\"}"));
        }
        byte[] index = bytes("{\"schemaVersion\":2,\"mediaType\":\"" + MediaTypes.INDEX + "\",\"manifests\":["
                + String.join(",", entries) + "]}");
        manifests.put(Digests.of(index), new Document(repository, index));
        return host + "/" + repository + "@" + Digests.of(index);
    }

    /** A base of two layers with a JDK and Maven, for both processors. The blocks are given in the wrong order. */
    CheckImage javaAndMaven() {
        String base = image("team/base", 2, BASE_ENVIRONMENT, "amd64", "arm64");
        ToolBlock maven = new ToolBlock("maven39", image("team/maven", 1, List.of(), "amd64", "arm64"),
                List.of("/opt/spire/tools/maven/3.9/bin"), Map.of());
        ToolBlock jdk = new ToolBlock("jdk21", image("team/jdk", 1, List.of(), "amd64", "arm64"),
                List.of("/opt/spire/tools/jdk/21/bin"), Map.of("JAVA_HOME", "/opt/spire/tools/jdk/21", "LANG", "C"));
        return new CheckImage(base, List.of(maven, jdk));
    }

    /** The same base with one tool, for one processor: the fewest layers there can be. */
    CheckImage small() {
        String base = image("team/base", 1, BASE_ENVIRONMENT, "amd64");
        return new CheckImage(base, List.of(new ToolBlock("jdk21", image("team/jdk", 1, List.of(), "amd64"),
                List.of("/opt/spire/tools/jdk/21/bin"), Map.of())));
    }

    /** The digest of the manifest that an image has for a processor. */
    String manifestOf(String reference, String arch) {
        for (JsonNode entry : json(manifests.get(digestOf(reference)).content()).path("manifests")) {
            if (entry.path("platform").path("architecture").asText().equals(arch)) {
                return entry.path("digest").asText();
            }
        }
        throw new IllegalArgumentException("no " + arch);
    }

    String configOf(String reference, String arch) {
        return json(manifests.get(manifestOf(reference, arch)).content()).path("config").path("digest").asText();
    }

    List<String> layersOf(String reference, String arch) {
        List<String> layers = new ArrayList<>();
        json(manifests.get(manifestOf(reference, arch)).content()).path("layers")
                .forEach(layer -> layers.add(layer.path("digest").asText()));
        return layers;
    }

    /** Puts other words of the same length behind a digest. */
    void change(Map<String, Document> documents, String digest, String from, String to) {
        Document document = documents.get(digest);
        String text = new String(document.content(), StandardCharsets.UTF_8);
        if (!text.contains(from) || from.length() != to.length()) {
            throw new IllegalArgumentException("this changes nothing, or the length too");
        }
        documents.put(digest, new Document(document.repository(), bytes(text.replace(from, to))));
    }

    static String digestOf(String reference) {
        return reference.substring(reference.indexOf('@') + 1);
    }

    static JsonNode json(byte[] content) {
        try {
            return JSON.readTree(content);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public byte[] manifest(ImageName part, String digest) {
        return read(manifests, part, digest);
    }

    @Override
    public byte[] config(ImageName part, String digest) {
        return read(blobs, part, digest);
    }

    private byte[] read(Map<String, Document> documents, ImageName part, String digest) {
        reads++;
        Document document = documents.get(digest);
        if (!part.host().equals(host) || document == null || !document.repository().equals(part.repository())) {
            throw new IllegalArgumentException("asked at the wrong place");
        }
        return document.content();
    }

    private static String descriptor(String mediaType, byte[] content, long added, String more) {
        return "{\"mediaType\":\"" + mediaType + "\",\"digest\":\"" + Digests.of(content) + "\",\"size\":"
                + (content.length + added) + more + "}";
    }

    private static String quoted(String text) {
        return "\"" + text + "\"";
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private byte[] tar(String name, byte[] content) {
        try {
            byte[] noise = new byte[layerBytes];
            new Random(1).nextBytes(noise);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            TarWriter tar = new TarWriter(bytes);
            tar.file(name.replace('/', '-'), content);
            tar.file("noise", noise);
            tar.end();
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] gzip(byte[] content) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(bytes)) {
            gzip.write(content);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return bytes.toByteArray();
    }
}
