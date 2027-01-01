package dev.codespire.checktools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Reads every row of {@code deploy/tools/tools.json} as the catalog. The images are built from that file, and a published
 * tag is never replaced, so a wrong kind must show on the pull request and not after the publish.
 */
class ToolsJsonTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** What {@code print_catalog} in {@code deploy/tools/tools.sh} prints of a row; it adds the image. */
    private static final List<String> PRINTED =
            List.of("id", "name", "label", "group", "kind", "needs", "path", "environment", "fault");

    private static final String DIGEST = "@sha256:" + "1".repeat(64);

    private static JsonNode toolsJson() throws IOException {
        String root = System.getProperty("spire.repoRoot");
        if (root == null || root.isBlank())
            throw new IllegalStateException("spire.repoRoot is unset: see spire-check-tools/build.gradle.kts");
        return JSON.readTree(Path.of(root, "deploy", "tools", "tools.json").toFile());
    }

    /** JSON is YAML, so the catalog reads it as it reads the printed file. */
    private static ToolCatalog catalogOf(JsonNode toolsJson) throws IOException {
        ObjectNode catalog = JSON.createObjectNode().put("base", "registry.invalid/test/base" + DIGEST);
        for (JsonNode row : toolsJson.get("tools")) {
            ObjectNode entry = catalog.withArray("tools").addObject();
            for (String field : PRINTED) {
                if (row.has(field)) entry.set(field, row.get(field));
            }
            entry.put("image", "registry.invalid/test/" + row.path("tool").asText() + DIGEST);
        }
        return ToolCatalog.parse(new ByteArrayInputStream(JSON.writeValueAsBytes(catalog)));
    }

    @Test
    void everyRowIsAToolOfTheCatalog() throws IOException {
        JsonNode file = toolsJson();

        List<Tool> tools = catalogOf(file).tools();

        assertFalse(tools.isEmpty());
        assertEquals(file.get("tools").findValuesAsText("id"), tools.stream().map(Tool::id).toList());
    }

    @Test
    void everyPathIsInTheFolderThatTheBlockFills() throws IOException {
        JsonNode file = toolsJson();
        ToolCatalog catalog = catalogOf(file);

        for (JsonNode row : file.get("tools")) {
            String folder = "/opt/spire/tools/" + row.get("tool").asText() + "/" + row.get("version").asText();
            List<String> path = catalog.find(row.get("id").asText()).orElseThrow().block().path();
            assertFalse(path.isEmpty(), row.get("id").asText());
            for (String entry : path) assertTrue((entry + "/").startsWith(folder + "/"), entry);
        }
    }

    /** A row gets a new version under the same id, and the screens then show the name for a build of the old one too. */
    @Test
    void aNameHasTheVersionLineAndNotTheVersion() throws IOException {
        for (JsonNode row : toolsJson().get("tools")) {
            String version = row.get("version").asText();
            String line = row.get("name").asText().replaceFirst("^.* ", "");
            assertTrue(version.startsWith(line + "."), row.get("id").asText() + " is not of the line " + line);
        }
    }

    @Test
    void aWrongKindOrNeedIsRefused() throws IOException {
        JsonNode wrongKind = toolsJson();
        ((ObjectNode) wrongKind.get("tools").get(0)).put("kind", "RUBY");
        assertThrows(IllegalArgumentException.class, () -> catalogOf(wrongKind));

        JsonNode wrongNeed = toolsJson();
        ((ObjectNode) wrongNeed.get("tools").get(0)).putArray("needs").add("RUBY");
        assertThrows(IllegalArgumentException.class, () -> catalogOf(wrongNeed));
    }
}
