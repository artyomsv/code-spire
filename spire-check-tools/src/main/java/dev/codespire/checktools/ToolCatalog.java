package dev.codespire.checktools;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import dev.codespire.contract.work.ToolBlock;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The tools this release knows, read from {@code check-tools.yaml}. The file ships with the release, so a release says
 * exactly which bytes a tool name means. Reading is strict: a mistake in the file stops the read and names the entry.
 */
public final class ToolCatalog {

    private static final String RESOURCE = "/check-tools.yaml";

    private static final Set<String> FILE_FIELDS = Set.of("base", "tools");

    private static final Set<String> TOOL_FIELDS =
            Set.of("id", "name", "label", "group", "kind", "needs", "image", "path", "environment", "fault");

    /** The id is the name of an image and a folder too, so this is the rule of `deploy/tools/tools.sh`, with a longest length. */
    private static final Pattern ID = Pattern.compile("[a-z0-9]+(?:-[a-z0-9]+)*");

    private static final int LONGEST_ID = 40;

    /** A short name goes into a reason between colons and into the sentences of the screens, so it has no other sign. */
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9.-]+(?: [A-Za-z0-9.-]+)*");

    private static final int LONGEST_NAME = 24;

    /** A tool's own folder, `/opt/spire/tools/<tool>/<version>`, or one below it. Group 1 is the tool's folder. */
    private static final Pattern TOOL_PATH = Pattern.compile(
            "(/opt/spire/tools/[a-z0-9-]+/[A-Za-z0-9._+-]+)(?:/[A-Za-z0-9._+-]+)*");

    // Trailing tokens: without it everything after a second "---" is dropped without a word.
    private static final ObjectMapper MAPPER = new ObjectMapper(new YAMLFactory())
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private final String base;
    private final List<Tool> tools;

    private ToolCatalog(String base, List<Tool> tools) {
        this.base = base;
        this.tools = List.copyOf(tools);
    }

    /** The catalog of this release. */
    public static ToolCatalog shipped() {
        try (InputStream file = ToolCatalog.class.getResourceAsStream(RESOURCE)) {
            if (file == null) throw new IllegalStateException("The tool catalog is not in the application");
            return parse(file);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read the tool catalog", e);
        }
    }

    /** A catalog in the form of the shipped file. The app uses {@link #shipped}; a test brings its own tools. */
    public static ToolCatalog parse(InputStream file) {
        JsonNode root = tree(file);
        if (!root.isObject()) throw invalid("the file", "is not a map with 'base' and 'tools'");
        refuseUnknownFields(root, FILE_FIELDS, "the file");
        JsonNode entries = root.get("tools");
        if (entries == null || !entries.isArray()) throw invalid("the file", "has no list 'tools'");

        List<Tool> tools = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        Set<String> names = new HashSet<>();
        for (int index = 0; index < entries.size(); index++) {
            Tool tool = tool(entries.get(index), "entry " + (index + 1));
            if (!ids.add(tool.id())) throw invalid("tool '" + tool.id() + "'", "is listed twice");
            // Two choices that read the same cannot be told apart.
            if (!names.add(tool.name())) throw invalid("tool '" + tool.id() + "'", "has the name of another tool");
            tools.add(tool);
        }

        String base = optionalText(root, "base", "the file");
        if (base == null && !tools.isEmpty()) throw invalid("the file", "lists tools and has no 'base'");
        if (base != null && !ToolBlock.isPinned(base))
            throw invalid("'base'", "needs an image as host/path@sha256:<digest>");
        return new ToolCatalog(base, tools);
    }

    /** Whether a text can be the id of a tool. Every tool of a catalog has such an id, and a caller's list may hold no other text. */
    public static boolean isId(String text) {
        return text != null && text.length() <= LONGEST_ID && ID.matcher(text).matches();
    }

    /** The image every tool block fits on, by digest; null when the file names no base. */
    public String base() {
        return base;
    }

    /** The tools, in the order of the file. */
    public List<Tool> tools() {
        return tools;
    }

    public Optional<Tool> find(String id) {
        return tools.stream().filter(tool -> tool.id().equals(id)).findFirst();
    }

    private static JsonNode tree(InputStream file) {
        try {
            return MAPPER.readTree(file);
        } catch (JsonProcessingException e) {
            // The file is our own, so the parser's words are safe to repeat.
            throw invalid("line " + (e.getLocation() == null ? "?" : e.getLocation().getLineNr()),
                    "cannot be read: " + e.getOriginalMessage());
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read the tool catalog", e);
        }
    }

    private static Tool tool(JsonNode entry, String position) {
        if (!entry.isObject()) throw invalid(position, "is not a map");
        JsonNode id = entry.get("id");
        String name = id != null && id.isTextual() ? "tool '" + id.textValue() + "'" : position;
        refuseUnknownFields(entry, TOOL_FIELDS, name);

        String toolId = text(entry, "id", name);
        if (!isId(toolId)) throw invalid(name, "needs an id of a-z, 0-9 and single hyphens, at most " + LONGEST_ID + " long");
        String image = text(entry, "image", name);
        if (!ToolBlock.isPinned(image)) throw invalid(name, "needs an image as host/path@sha256:<digest>");
        if (absent(entry, "path")) throw invalid(name, "has no 'path'");
        return new Tool(toolId, shortName(entry, name), text(entry, "label", name), text(entry, "group", name),
                kind(text(entry, "kind", name), name), needs(entry, name),
                block(toolId, image, path(entry, name), environment(entry, name), name),
                optionalText(entry, "fault", name));
    }

    private static String shortName(JsonNode entry, String name) {
        String shortName = text(entry, "name", name);
        if (shortName.length() > LONGEST_NAME || !NAME.matcher(shortName).matches())
            throw invalid(name, "needs a 'name' of letters, digits, dots, hyphens and single spaces, at most " + LONGEST_NAME + " long");
        return shortName;
    }

    private static ToolBlock block(String id, String image, List<String> path, Map<String, String> environment,
                                   String name) {
        try {
            return new ToolBlock(id, image, path, environment);
        } catch (IllegalArgumentException e) {
            // The block does not know which entry it comes from.
            throw invalid(name, "is refused: " + e.getMessage());
        }
    }

    /** A block writes only below its own folder, so every `PATH` entry it adds is there. */
    private static List<String> path(JsonNode entry, String name) {
        List<String> paths = texts(entry, "path", name);
        String folder = null;
        for (String path : paths) {
            Matcher matcher = TOOL_PATH.matcher(path);
            // The pattern takes dots, so "." and ".." are refused here.
            boolean climbs = List.of(path.split("/")).stream().anyMatch(part -> part.equals(".") || part.equals(".."));
            if (!matcher.matches() || climbs)
                throw invalid(name, "has a path outside /opt/spire/tools/<tool>/<version>: '" + path + "'");
            if (folder != null && !folder.equals(matcher.group(1)))
                throw invalid(name, "has paths in two tool folders");
            folder = matcher.group(1);
        }
        return paths;
    }

    private static void refuseUnknownFields(JsonNode node, Set<String> known, String name) {
        for (Iterator<String> fields = node.fieldNames(); fields.hasNext(); ) {
            String field = fields.next();
            if (!known.contains(field)) throw invalid(name, "has an unknown property '" + field + "'");
        }
    }

    private static boolean absent(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull();
    }

    private static String text(JsonNode node, String field, String name) {
        String value = optionalText(node, field, name);
        if (value == null) throw invalid(name, "has no '" + field + "'");
        return value;
    }

    private static String optionalText(JsonNode node, String field, String name) {
        if (absent(node, field)) return null;
        return requireText(node.get(field), field, name);
    }

    private static String requireText(JsonNode value, String field, String name) {
        if (!value.isTextual() || value.textValue().isBlank())
            throw invalid(name, "needs text in '" + field + "'");
        return value.textValue();
    }

    private static List<String> texts(JsonNode node, String field, String name) {
        if (absent(node, field)) return List.of();
        JsonNode list = node.get(field);
        if (!list.isArray()) throw invalid(name, "needs a list in '" + field + "'");
        List<String> values = new ArrayList<>();
        for (JsonNode value : list) values.add(requireText(value, field, name));
        return values;
    }

    private static Map<String, String> environment(JsonNode entry, String name) {
        if (absent(entry, "environment")) return Map.of();
        JsonNode map = entry.get("environment");
        if (!map.isObject()) throw invalid(name, "needs a map in 'environment'");
        Map<String, String> values = new LinkedHashMap<>();
        for (Iterator<String> fields = map.fieldNames(); fields.hasNext(); ) {
            String field = fields.next();
            // It would go around the rule for 'path'. Any letter case, so that no reader has to know which one counts.
            if (field.equalsIgnoreCase("PATH"))
                throw invalid(name, "sets '" + field + "' in 'environment'; its folders belong in 'path'");
            // An empty value is a value: it clears a variable of the image below.
            if (!map.get(field).isTextual()) throw invalid(name, "needs text in 'environment." + field + "'");
            values.put(field, map.get(field).textValue());
        }
        return values;
    }

    private static Set<ToolKind> needs(JsonNode entry, String name) {
        Set<ToolKind> needs = EnumSet.noneOf(ToolKind.class);
        for (String value : texts(entry, "needs", name)) needs.add(kind(value, name));
        return needs;
    }

    private static ToolKind kind(String value, String name) {
        for (ToolKind kind : ToolKind.values()) {
            if (kind.name().equals(value)) return kind;
        }
        throw invalid(name, "has an unknown kind '" + value + "'");
    }

    private static IllegalArgumentException invalid(String where, String what) {
        return new IllegalArgumentException("Tool catalog: " + where + " " + what);
    }
}
