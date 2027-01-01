package dev.codespire.checktools;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ToolCatalogTest {

    private static final String PINNED = "registry.invalid/test/x@sha256:" + "1".repeat(64);
    private static final String BASE = "base: " + PINNED + "\n";
    private static final String ENTRY = """
            tools:
              - id: jdk21
                name: TEST JDK 21
                label: TEST JDK 21.0.0
                group: Java
                kind: JDK
                image: %s
                path: [/opt/spire/tools/jdk/21/bin]
            """.formatted(PINNED);

    private static ToolCatalog parse(String yaml) {
        return ToolCatalog.parse(new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8)));
    }

    private static void refused(String yaml, String... words) {
        String message = assertThrows(IllegalArgumentException.class, () -> parse(yaml)).getMessage();
        for (String word : words) assertTrue(message.contains(word), message);
    }

    /** The ids are written out, so that an empty file fails. A stored setup can name each of them, so none may go. */
    @Test
    void theShippedCatalogHasThePublishedTools() {
        assertEquals(List.of("jdk17", "jdk21", "jdk25", "graalvm21", "maven39", "gradle8", "gradle9", "kotlin25",
                "node22", "node24", "yarn4", "pnpm12"), ToolCatalog.shipped().tools().stream().map(Tool::id).toList());
    }

    /** The form warns about these. The sentence is copied by hand into the catalog when nothing is published, so it can be forgotten. */
    @Test
    void theShippedToolsWithAKnownFaultSaySo() {
        assertEquals(List.of("graalvm21", "node22", "node24"),
                ToolCatalog.shipped().tools().stream().filter(tool -> tool.fault() != null).map(Tool::id).toList());
    }

    /** Reading the file proves the digests. A tool from another place would be one that our workflow did not sign. */
    @Test
    void theShippedImagesAreThePublishedOnes() {
        ToolCatalog shipped = ToolCatalog.shipped();

        assertNotNull(shipped.base());
        assertTrue(shipped.base().startsWith("ghcr.io/artyomsv/spire-check-base@sha256:"), shipped.base());
        List<String> images = shipped.tools().stream().map(tool -> tool.block().image()).toList();
        for (String image : images) assertTrue(image.startsWith("ghcr.io/artyomsv/spire-tool-"), image);
        assertEquals(images.size(), Set.copyOf(images).size(), "two tools have one image");
    }

    @Test
    void aBaseWithoutToolsIsKept() {
        assertEquals(PINNED, parse(BASE + "tools: []\n").base());
    }

    @Test
    void anEntryThatIsNoMapIsRefused() {
        refused(BASE + "tools: [jdk21]\n", "entry 1", "is not a map");
    }

    @Test
    void anEnvironmentValueMayBeEmptyAndIsText() {
        assertEquals(Map.of("JAVA_TOOL_OPTIONS", ""), parse(BASE + ENTRY + "    environment: {JAVA_TOOL_OPTIONS: ''}\n")
                .tools().getFirst().block().environment());
        for (String value : List.of("1", "true", "null", "[a]")) {
            refused(BASE + ENTRY + "    environment: {A: " + value + "}\n", "tool 'jdk21'", "text in 'environment.A'");
        }
    }

    @Test
    void aVariableThatTheBlockRefusesNamesTheTool() {
        refused(BASE + ENTRY + "    environment: {'JAVA_HOME=bad': x}\n", "tool 'jdk21'", "is refused", "a name of");
    }

    private static String withPath(String path) {
        return BASE + ENTRY.replace("path: [/opt/spire/tools/jdk/21/bin]", "path: [" + path + "]");
    }

    @Test
    void aPathOutsideAToolFolderIsRefused() {
        for (String path : List.of("/usr/bin", "/opt/spire/tools/../../usr/bin", "/opt/spire/tools/jdk/..",
                "/opt/spire/tools/jdk/21/./bin", "'/opt/spire/tools/jdk/21:/usr/bin'", "/opt/spire/tools/jdk",
                "/opt/spire/tools/jdk/21/", "/opt/spire/tools/jdk//bin", "/opt/spire/tools/JDK/21",
                "'/opt/spire/tools/jdk/21/my bin'")) {
            refused(withPath(path), "tool 'jdk21'", "outside /opt/spire/tools/<tool>/<version>");
        }
    }

    @Test
    void pathsInTwoToolFoldersAreRefused() {
        refused(withPath("/opt/spire/tools/jdk/21/bin, /opt/spire/tools/jdk/25/bin"), "tool 'jdk21'",
                "two tool folders");
    }

    @Test
    void aDeeperFolderOfTheToolIsAPath() {
        ToolCatalog catalog = parse(withPath("/opt/spire/tools/jdk/21.0.4_7+1, /opt/spire/tools/jdk/21.0.4_7+1/lib/x"));

        assertEquals(List.of("/opt/spire/tools/jdk/21.0.4_7+1", "/opt/spire/tools/jdk/21.0.4_7+1/lib/x"),
                catalog.tools().getFirst().block().path());
    }

    @Test
    void textAfterASecondDocumentMarkIsRefused() {
        refused(BASE + ENTRY + "---\ntools: []\n", "cannot be read");
    }

    @Test
    void anEntryIsReadWithAllItsFields() {
        ToolCatalog catalog = parse(BASE + ENTRY + """
                    needs: [NODE]
                    environment: {JAVA_HOME: /opt/spire/tools/jdk/21}
                    fault: TEST fault sentence.
                """);

        Tool tool = catalog.find("jdk21").orElseThrow();
        assertEquals(PINNED, catalog.base());
        assertEquals("TEST JDK 21", tool.name());
        assertEquals("TEST JDK 21.0.0", tool.label());
        assertEquals("Java", tool.group());
        assertEquals(ToolKind.JDK, tool.kind());
        assertEquals(Set.of(ToolKind.NODE), tool.needs());
        assertEquals("jdk21", tool.block().id());
        assertEquals(PINNED, tool.block().image());
        assertEquals(List.of("/opt/spire/tools/jdk/21/bin"), tool.block().path());
        assertEquals(Map.of("JAVA_HOME", "/opt/spire/tools/jdk/21"), tool.block().environment());
        assertEquals("TEST fault sentence.", tool.fault());
    }

    @Test
    void anEnvironmentThatSetsThePathIsRefused() {
        for (String variable : List.of("PATH", "Path", "path")) {
            refused(BASE + ENTRY + "    environment: {" + variable + ": /usr/bin}\n", "tool 'jdk21'",
                    "sets '" + variable + "' in 'environment'");
        }
        assertEquals(Map.of("MODULE_PATH", "x"), parse(BASE + ENTRY + "    environment: {MODULE_PATH: x}\n")
                .tools().getFirst().block().environment());
    }

    @Test
    void theOptionalFieldsMayBeAbsent() {
        Tool tool = parse(BASE + ENTRY).tools().getFirst();

        assertEquals(Set.of(), tool.needs());
        assertEquals(Map.of(), tool.block().environment());
        assertNull(tool.fault());
    }

    @Test
    void anEmptyCatalogNeedsNoBase() {
        ToolCatalog catalog = parse("tools: []\n");

        assertNull(catalog.base());
        assertEquals(List.of(), catalog.tools());
    }

    @Test
    void toolsWithoutABaseAreRefused() {
        refused(ENTRY, "no 'base'");
    }

    @Test
    void aBaseWithoutADigestIsRefused() {
        refused("base: registry.invalid/test/x:1\ntools: []\n", "'base'", "digest");
    }

    @Test
    void anUnknownPropertyIsRefused() {
        refused(BASE + "extra: 1\n" + ENTRY, "unknown property 'extra'");
        refused(BASE + ENTRY + "    colour: red\n", "tool 'jdk21'", "unknown property 'colour'");
    }

    /** A save refuses such an id, so a tool that has one could be offered and never picked. */
    @Test
    void anIdThatNoListMayHoldIsRefused() {
        for (String bad : List.of("JDK21", "jdk--21", "-jdk", "jdk.21", "jdk 21", "x".repeat(41))) {
            refused(BASE + ENTRY.replace("id: jdk21", "id: '" + bad + "'"), "tool '" + bad + "'", "needs an id");
        }
        assertEquals("x-" + "1".repeat(38), parse(BASE + ENTRY.replace("id: jdk21", "id: x-" + "1".repeat(38))).tools().getFirst().id());
    }

    /** The reason {@code tool_needs:<name>:<KIND>} is read by its colons. */
    @Test
    void aNameThatNoSentenceCanHoldIsRefused() {
        for (String bad : List.of("JDK: 21", "JDK  21", " JDK 21", "JDK 21 ", "JDK 21 (TEST)", "JDK`21", "x".repeat(25))) {
            refused(BASE + ENTRY.replace("name: TEST JDK 21", "name: '" + bad + "'"), "tool 'jdk21'", "needs a 'name'");
        }
        assertEquals("x".repeat(24), parse(BASE + ENTRY.replace("name: TEST JDK 21", "name: " + "x".repeat(24))).tools().getFirst().name());
    }

    @Test
    void twoToolsWithOneNameAreRefused() {
        refused(BASE + ENTRY + ENTRY.substring("tools:\n".length()).replace("id: jdk21", "id: jdk25"), "tool 'jdk25'", "name of another tool");
    }

    @Test
    void anIdListedTwiceIsRefused() {
        refused(BASE + ENTRY + ENTRY.substring("tools:\n".length()), "tool 'jdk21'", "twice");
    }

    @Test
    void aKeyWrittenTwiceIsRefused() {
        refused(BASE + ENTRY + "    group: Node\n", "group");
    }

    @Test
    void aMissingFieldIsRefused() {
        for (String field : List.of("name", "label", "group", "kind", "image", "path")) {
            String without = ENTRY.lines().filter(line -> !line.strip().startsWith(field + ":"))
                    .reduce("", (all, line) -> all + line + "\n");

            refused(BASE + without, "tool 'jdk21'", "no '" + field + "'");
        }
        refused(BASE + ENTRY.replace("- id: jdk21\n    name", "- name"), "entry 1", "no 'id'");
        refused(BASE, "no list 'tools'");
    }

    @Test
    void anUnknownKindIsRefused() {
        refused(BASE + ENTRY.replace("kind: JDK", "kind: RUBY"), "tool 'jdk21'", "unknown kind 'RUBY'");
        refused(BASE + ENTRY + "    needs: [RUBY]\n", "tool 'jdk21'", "unknown kind 'RUBY'");
    }

    @Test
    void anImageWithoutADigestIsRefused() {
        refused(BASE + ENTRY.replace("image: " + PINNED, "image: registry.invalid/test/x:21"),
                "tool 'jdk21'", "digest");
    }

    @Test
    void aValueOfTheWrongShapeIsRefused() {
        refused(BASE + ENTRY.replace("label: TEST JDK 21.0.0", "label: 21"), "tool 'jdk21'", "text in 'label'");
        refused(BASE + ENTRY.replace("path: [/opt/spire/tools/jdk/21/bin]", "path: /opt/spire/tools"),
                "tool 'jdk21'", "list in 'path'");
        refused(BASE + ENTRY + "    environment: [A]\n", "tool 'jdk21'", "map in 'environment'");
        refused("", "not a map");
    }
}
