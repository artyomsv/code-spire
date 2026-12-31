package dev.codespire.contract.work;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CheckImageTest {

    private static final String BASE = image("base", '0');
    private static final ToolBlock JDK = new ToolBlock("jdk21", image("jdk21", '1'),
            List.of("/opt/spire/tools/jdk/21/bin"), Map.of("JAVA_HOME", "/opt/spire/tools/jdk/21"));
    private static final ToolBlock MAVEN = new ToolBlock("maven39", image("maven39", '2'),
            List.of("/opt/spire/tools/maven/3.9/bin"), Map.of());

    private static String image(String name, char digit) {
        return "registry.invalid/test/" + name + "@sha256:" + String.valueOf(digit).repeat(64);
    }

    private static String keyOf(String base, ToolBlock... blocks) {
        return new CheckImage(base, List.of(blocks)).key();
    }

    @Test
    void theKeyIs64HexAndIgnoresTheOrderOfTheBlocks() {
        assertTrue(keyOf(BASE, JDK, MAVEN).matches("[0-9a-f]{64}"));
        assertEquals(keyOf(BASE, JDK, MAVEN), keyOf(BASE, MAVEN, JDK));
        assertEquals(new CheckImage(BASE, List.of(JDK, MAVEN)), new CheckImage(BASE, List.of(MAVEN, JDK)));
    }

    @Test
    void anotherBaseOrBlockDigestGivesAnotherKey() {
        String key = keyOf(BASE, JDK);

        assertNotEquals(key, keyOf(image("base", '9'), JDK));
        assertNotEquals(key, keyOf(BASE, new ToolBlock("jdk21", image("jdk21", '9'), JDK.path(), JDK.environment())));
    }

    @Test
    void anotherPathOrEnvironmentGivesAnotherKey() {
        String key = keyOf(BASE, JDK);

        assertNotEquals(key, keyOf(BASE, new ToolBlock("jdk21", JDK.image(), List.of("/opt/spire/tools/jdk/21/sbin"),
                JDK.environment())));
        assertNotEquals(key, keyOf(BASE, new ToolBlock("jdk21", JDK.image(), JDK.path(),
                Map.of("JAVA_HOME", "/opt/spire/tools/jdk/other"))));
        assertNotEquals(key, keyOf(BASE, new ToolBlock("jdk21", JDK.image(), JDK.path(),
                Map.of("JDK_HOME", "/opt/spire/tools/jdk/21"))));
    }

    @Test
    void oneBlockIdTwiceIsRefused() {
        ToolBlock other = new ToolBlock("jdk21", image("jdk21", '9'), JDK.path(), JDK.environment());

        assertThrows(IllegalArgumentException.class, () -> new CheckImage(BASE, List.of(JDK, other)));
        assertThrows(IllegalArgumentException.class, () -> new CheckImage(BASE, List.of(JDK, JDK)));
    }

    @Test
    void theAgentImageHasNoKey() {
        assertTrue(CheckImage.AGENT.isAgent());
        assertFalse(new CheckImage(BASE, List.of(JDK)).isAgent());
        assertThrows(IllegalStateException.class, CheckImage.AGENT::key);
    }

    @Test
    void onlyABaseWithBlocksOrNothingIsAnImage() {
        assertThrows(IllegalArgumentException.class, () -> new CheckImage(null, List.of(JDK)));
        assertThrows(IllegalArgumentException.class, () -> new CheckImage(BASE, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new CheckImage("registry.invalid/test/base:1", List.of(JDK)));
        assertThrows(IllegalArgumentException.class,
                () -> new ToolBlock("jdk21", "registry.invalid/test/jdk21:21", List.of(), Map.of()));
        assertEquals(CheckImage.AGENT, new CheckImage(null, null));
    }

    @Test
    void aBlockKeepsItsPathOrderAndSortsItsEnvironment() {
        List<String> path = new ArrayList<>(List.of("/opt/spire/tools/b", "/opt/spire/tools/a"));
        Map<String, String> environment = new LinkedHashMap<>();
        environment.put("B", "2");
        environment.put("A", "1");

        ToolBlock block = new ToolBlock("jdk21", JDK.image(), path, environment);
        path.clear();
        environment.clear();

        assertEquals(List.of("/opt/spire/tools/b", "/opt/spire/tools/a"), block.path());
        assertEquals(List.of("A", "B"), List.copyOf(block.environment().keySet()));
    }

    @Test
    void anImageReadsBackFromJsonAsItWasWritten() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        for (CheckImage image : List.of(CheckImage.AGENT, new CheckImage(BASE, List.of(JDK, MAVEN)))) {
            String json = mapper.writeValueAsString(image);

            assertFalse(json.contains("\"agent\""), json);
            assertEquals(image, mapper.readValue(json, CheckImage.class));
        }
    }
}
