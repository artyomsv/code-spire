package dev.codespire.imagestore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.work.CheckImage;
import dev.codespire.contract.work.ToolBlock;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Makes an image of a base and its tool blocks by writing new documents that point to the published layers. The same parts
 * give the same bytes, so two workers that make one image at once write the same.
 *
 * <p>Every document is checked against the digest that names it, from the bound digest of the part down. So a layer is
 * trusted only as far as the approval that named the part.
 */
final class ImageComposer {

    private static final String CREATED = "1970-01-01T00:00:00Z";

    private static final String USER = "1001";

    private static final String WORKING_DIRECTORY = "/workspace";

    /** What a runtime uses for an image that sets no {@code PATH}. */
    private static final String DEFAULT_PATH = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin";

    /** A system or a processor as an image names it. */
    private static final Pattern PLATFORM_PART = Pattern.compile("[a-z0-9]+");

    private static final ObjectMapper JSON = new ObjectMapper();

    private final PublishedParts parts;

    /** By key. The parts are named by digest, so an entry is never out of date. */
    private final Map<String, ComposedImage> made = new ConcurrentHashMap<>();

    ImageComposer(PublishedParts parts) {
        this.parts = parts;
    }

    ComposedImage compose(CheckImage image) {
        String key = image.key();
        ComposedImage known = made.get(key);
        if (known != null) {
            return known;
        }
        // Not computeIfAbsent: it would hold up every other image while a registry is read.
        ComposedImage composed = make(key, image);
        ComposedImage first = made.putIfAbsent(key, composed);
        return first == null ? composed : first;
    }

    private ComposedImage make(String key, CheckImage image) {
        List<Part> all = new ArrayList<>();
        all.add(part(image.base()));
        for (ToolBlock block : image.blocks()) {
            all.add(part(block.image()));
        }
        TreeSet<String> shared = new TreeSet<>(all.getFirst().platforms().keySet());
        all.forEach(part -> shared.retainAll(part.platforms().keySet()));
        if (shared.isEmpty()) {
            throw new ImageStoreException(ImageStoreFault.BLOCK_MISSING);
        }
        List<Platform> platforms = shared.stream().map(name -> platform(name, all, image.blocks())).toList();
        byte[] index = index(platforms);
        return new ComposedImage(key, Digests.of(index), index, platforms);
    }

    /** The platforms of one part, by {@code os/arch}. */
    private Part part(String reference) {
        ImageName name = ImageName.of(reference);
        JsonNode index = document(parts.manifest(name, name.digest()), name.digest());
        Map<String, Descriptor> platforms = new TreeMap<>();
        for (JsonNode entry : list(index, "manifests")) {
            String os = entry.path("platform").path("os").asText();
            String arch = entry.path("platform").path("architecture").asText();
            // A builder's note about an image, which has no platform of its own.
            if (os.equals("unknown")) {
                continue;
            }
            // A runtime finds an image by both, so an entry without one of them would be an image that nobody can pull.
            if (!PLATFORM_PART.matcher(os).matches() || !PLATFORM_PART.matcher(arch).matches()) {
                throw changed();
            }
            // Two images for one processor differ in a variant, and nothing here could choose between them.
            if (platforms.put(os + "/" + arch, descriptor(entry)) != null) {
                throw changed();
            }
        }
        return new Part(name, platforms);
    }

    private Platform platform(String platform, List<Part> all, List<ToolBlock> blocks) {
        List<Layer> layers = new ArrayList<>();
        List<String> diffIds = new ArrayList<>();
        List<String> baseEnvironment = List.of();
        for (Part part : all) {
            boolean isBase = part == all.getFirst();
            Content content = content(part.name(), part.platforms().get(platform));
            // More than one layer would be a tool that nobody checked as a block.
            if (!isBase && content.layers().size() != 1) {
                throw changed();
            }
            if (isBase) {
                baseEnvironment = content.environment();
            }
            layers.addAll(content.layers());
            diffIds.addAll(content.diffIds());
        }
        String os = platform.substring(0, platform.indexOf('/'));
        String arch = platform.substring(platform.indexOf('/') + 1);
        byte[] config = config(os, arch, environment(baseEnvironment, blocks), diffIds);
        return new Platform(os, arch, manifest(config, layers), config, layers);
    }

    private Content content(ImageName name, Descriptor at) {
        JsonNode manifest = document(parts.manifest(name, at.digest()), at);
        Descriptor configAt = descriptor(manifest.path("config"));
        JsonNode config = document(parts.config(name, configAt.digest()), configAt);
        List<Layer> layers = new ArrayList<>();
        for (JsonNode layer : list(manifest, "layers")) {
            if (!MediaTypes.GZIP_LAYERS.contains(layer.path("mediaType").asText())) {
                throw changed();
            }
            Descriptor descriptor = descriptor(layer);
            // No tool is near it, and an archive could not hold it.
            if (descriptor.size() > TarWriter.LARGEST_FILE) {
                throw changed();
            }
            layers.add(new Layer(name.host(), name.repository(), descriptor.digest(), descriptor.size()));
        }
        List<String> diffIds = new ArrayList<>();
        for (JsonNode diffId : list(config.path("rootfs"), "diff_ids")) {
            diffIds.add(digest(diffId));
        }
        if (layers.isEmpty() || layers.size() != diffIds.size()) {
            throw changed();
        }
        List<String> environment = new ArrayList<>();
        config.path("config").path("Env").forEach(variable -> environment.add(variable.asText()));
        return new Content(layers, diffIds, environment);
    }

    /** The folders of the tools come first, so a tool wins over a program of the base with the same name. */
    private static List<String> environment(List<String> base, List<ToolBlock> blocks) {
        Map<String, String> variables = new LinkedHashMap<>();
        for (String variable : base) {
            int equals = variable.indexOf('=');
            if (equals < 1) {
                throw changed();
            }
            variables.put(variable.substring(0, equals), variable.substring(equals + 1));
        }
        List<String> path = new ArrayList<>();
        blocks.forEach(block -> path.addAll(block.path()));
        path.add(variables.getOrDefault("PATH", DEFAULT_PATH));
        blocks.forEach(block -> variables.putAll(block.environment()));
        variables.put("PATH", String.join(":", path));
        return variables.entrySet().stream().map(set -> set.getKey() + "=" + set.getValue()).toList();
    }

    private static byte[] config(String os, String arch, List<String> environment, List<String> diffIds) {
        ObjectNode root = JSON.createObjectNode();
        root.put("created", CREATED).put("architecture", arch).put("os", os);
        ObjectNode config = root.putObject("config");
        config.put("User", USER).put("WorkingDir", WORKING_DIRECTORY);
        ArrayNode variables = config.putArray("Env");
        environment.forEach(variables::add);
        ArrayNode ids = root.putObject("rootfs").put("type", "layers").putArray("diff_ids");
        diffIds.forEach(ids::add);
        return bytes(root);
    }

    private static byte[] manifest(byte[] config, List<Layer> layers) {
        ObjectNode root = JSON.createObjectNode();
        root.put("schemaVersion", 2).put("mediaType", MediaTypes.MANIFEST);
        describe(root.putObject("config"), MediaTypes.CONFIG, Digests.of(config), config.length);
        ArrayNode list = root.putArray("layers");
        layers.forEach(layer -> describe(list.addObject(), MediaTypes.LAYER, layer.digest(), layer.size()));
        return bytes(root);
    }

    private static byte[] index(List<Platform> platforms) {
        ObjectNode root = JSON.createObjectNode();
        root.put("schemaVersion", 2).put("mediaType", MediaTypes.INDEX);
        ArrayNode list = root.putArray("manifests");
        for (Platform platform : platforms) {
            byte[] manifest = platform.manifest();
            ObjectNode entry = list.addObject();
            describe(entry, MediaTypes.MANIFEST, Digests.of(manifest), manifest.length);
            entry.putObject("platform").put("architecture", platform.arch()).put("os", platform.os());
        }
        return bytes(root);
    }

    private static void describe(ObjectNode node, String mediaType, String digest, long size) {
        node.put("mediaType", mediaType).put("digest", digest).put("size", size);
    }

    private static byte[] bytes(ObjectNode document) {
        try {
            return JSON.writeValueAsBytes(document);
        } catch (IOException e) {
            throw new UncheckedIOException("a document of plain values can always be written", e);
        }
    }

    private static JsonNode document(byte[] content, Descriptor at) {
        if (content.length != at.size()) {
            throw changed();
        }
        return document(content, at.digest());
    }

    private static JsonNode document(byte[] content, String digest) {
        try {
            return JSON.readTree(Digests.require(content, digest));
        } catch (IOException e) {
            // The parser's words can quote the answer, so they are left out.
            throw changed();
        }
    }

    private static JsonNode list(JsonNode node, String field) {
        JsonNode list = node.path(field);
        if (!list.isArray()) {
            throw changed();
        }
        return list;
    }

    private static Descriptor descriptor(JsonNode node) {
        long size = node.path("size").asLong();
        if (size <= 0) {
            throw changed();
        }
        return new Descriptor(digest(node.path("digest")), size);
    }

    /** It becomes a part of an address and of a file name, so nothing else passes. */
    private static String digest(JsonNode node) {
        String digest = node.asText();
        if (!Digests.isDigest(digest)) {
            throw changed();
        }
        return digest;
    }

    private static ImageStoreException changed() {
        return new ImageStoreException(ImageStoreFault.BLOCK_CHANGED);
    }

    private record Descriptor(String digest, long size) {
    }

    private record Part(ImageName name, Map<String, Descriptor> platforms) {
    }

    private record Content(List<Layer> layers, List<String> diffIds, List<String> environment) {
    }
}
