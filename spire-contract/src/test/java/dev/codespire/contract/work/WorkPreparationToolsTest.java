package dev.codespire.contract.work;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.worksource.WorkIssueLocation;
import dev.codespire.worksource.WorkIssueRef;
import dev.codespire.worksource.WorkSourceType;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The images of the checks are a part of what a person approves. The three hashes are written out, not computed here: an
 * open approval holds such a hash, so a change of one of them ends open approvals.
 */
class WorkPreparationToolsTest {

    private static final String WITH_NOTHING_SET = "9d6863aa9965f18bc2e4be70f8bbe9614cb4795cd9dec59f7fdd41f96da8b3d6";
    private static final String WITH_INTERNET_AND_TOOLCHAIN = "0487f3c5419f0d350bd67463e650156a55f5d7753e860911018b5e9ead5ec99b";
    private static final String WITH_TOOLS_TOO = "7d5af140b2102bf87f37d6475daff8c4d8c199b953428289fb32cff509fddf45";

    private static final String BASE = image("base", '0');
    private static final String BIN = "/opt/spire/tools/jdk/21/bin";
    private static final Map<String, String> HOME = Map.of("JAVA_HOME", "/opt/spire/tools/jdk/21");
    private static final ToolBlock JDK = new ToolBlock("jdk21", image("jdk21", '1'), List.of(BIN), HOME);
    private static final AgentInternet ONE_HOST = new AgentInternet(AgentInternet.Mode.HOSTS, List.of("a.example.test"));

    private static String image(String name, char digit) {
        return "registry.invalid/test/" + name + "@sha256:" + String.valueOf(digit).repeat(64);
    }

    /** Two checks, at the version that a build setup's preparation has. */
    private static WorkPreparation plain() {
        WorkPreparation.Artifact artifact = new WorkPreparation.Artifact(new WorkIssueLocation(new WorkIssueRef(
                WorkSourceType.GITHUB, "https://tracker.example.test", "TEST-project", "71"), "71",
                URI.create("https://tracker.example.test/71")), "a".repeat(64));
        return new WorkPreparation(artifact, artifact, "main", "c".repeat(40), "codex", "TEST-model", "TEST-operator",
                WorkPreparation.VERIFY_BINDING, null, null, List.of("TEST-first", "TEST-second"), 60);
    }

    private static WorkPreparation withInternetAndToolchain() {
        return plain().withAgentInternet(ONE_HOST).withToolchain("test-java");
    }

    private static List<CheckImage> firstRunsIn(String base, ToolBlock block) {
        return List.of(new CheckImage(base, List.of(block)), CheckImage.AGENT);
    }

    private static String bindingWith(String base, ToolBlock block) {
        return plain().withCheckImages(firstRunsIn(base, block)).binding();
    }

    @Test
    void theFormFromBeforeTheToolsIsAPreparationWithoutTools() {
        WorkPreparation.Artifact artifact = plain().plan();

        assertEquals(new WorkPreparation(artifact, artifact, "main", "c".repeat(40), "codex", "TEST-model", "TEST-operator",
                        WorkPreparation.VERIFY_BINDING, null, null, List.of("TEST-first", "TEST-second"), 60, ONE_HOST, "test-java", List.of()),
                new WorkPreparation(artifact, artifact, "main", "c".repeat(40), "codex", "TEST-model", "TEST-operator",
                        WorkPreparation.VERIFY_BINDING, null, null, List.of("TEST-first", "TEST-second"), 60, ONE_HOST, "test-java"));
    }

    @Test
    void aPreparationWithoutToolsHashesAsBefore() {
        assertEquals(WITH_NOTHING_SET, plain().binding());
        assertEquals(WITH_INTERNET_AND_TOOLCHAIN, withInternetAndToolchain().binding());
    }

    @Test
    void aPreparationWhereEveryCheckUsesTheAgentImageHashesAsBefore() {
        WorkPreparation prepared = plain().withCheckImages(List.of(CheckImage.AGENT, CheckImage.AGENT));

        assertEquals(WITH_NOTHING_SET, prepared.binding());
        assertEquals(plain(), prepared);
    }

    @Test
    void aPreparationWithToolsKeepsItsHash() {
        assertEquals(WITH_TOOLS_TOO, withInternetAndToolchain().withCheckImages(firstRunsIn(BASE, JDK)).binding());
    }

    @Test
    void anotherBlockDigestPathOrVariableChangesTheHash() {
        String bound = bindingWith(BASE, JDK);

        assertNotEquals(bound, bindingWith(image("base", '9'), JDK));
        assertNotEquals(bound, bindingWith(BASE, new ToolBlock("jdk21", image("jdk21", '9'), List.of(BIN), HOME)));
        assertNotEquals(bound, bindingWith(BASE, new ToolBlock("jdk21", JDK.image(), List.of(BIN + "/other"), HOME)));
        assertNotEquals(bound, bindingWith(BASE, new ToolBlock("jdk21", JDK.image(), List.of(BIN), Map.of("JAVA_HOME", "/other"))));
        assertNotEquals(bound, bindingWith(BASE, new ToolBlock("jdk21", JDK.image(), List.of(BIN),
                Map.of("JDK_HOME", "/opt/spire/tools/jdk/21"))));
    }

    @Test
    void movingAToolToAnotherCheckChangesTheHash() {
        List<CheckImage> second = firstRunsIn(BASE, JDK).reversed();

        assertNotEquals(bindingWith(BASE, JDK), plain().withCheckImages(second).binding());
    }

    @Test
    void aListOfImagesOfAnotherLengthThanTheCommandsIsRefused() {
        CheckImage tools = new CheckImage(BASE, List.of(JDK));

        assertThrows(IllegalArgumentException.class, () -> plain().withCheckImages(List.of(tools)));
        assertThrows(IllegalArgumentException.class, () -> plain().withCheckImages(List.of(tools, tools, tools)));
    }

    @Test
    void everyWitherKeepsTheImages() {
        List<CheckImage> images = firstRunsIn(BASE, JDK);
        WorkPreparation prepared = plain().withCheckImages(images);

        assertEquals(images, prepared.withAgentInternet(ONE_HOST).checkImages());
        assertEquals(images, prepared.withToolchain("test-java").checkImages());
        WorkPreparation again = withInternetAndToolchain().withCheckImages(images);
        assertEquals(ONE_HOST, again.agentInternet());
        assertEquals("test-java", again.toolchain());
    }

    /** A property that only a getter writes, as {@code isAgent} would, makes the strict read fail. */
    @Test
    void theImagesReadBackFromTheStoredPreparation() throws Exception {
        ObjectMapper strict = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        WorkPreparation prepared = withInternetAndToolchain().withCheckImages(firstRunsIn(BASE, JDK));

        WorkPreparation read = strict.readValue(strict.writeValueAsString(prepared), WorkPreparation.class);

        assertEquals(prepared, read);
        assertEquals(WITH_TOOLS_TOO, read.binding());
    }

    @Test
    void aPreparationStoredBeforeTheToolsHasNone() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode stored = mapper.valueToTree(plain());
        stored.remove("checkImages");

        WorkPreparation read = mapper.treeToValue(stored, WorkPreparation.class);

        assertEquals(List.of(), read.checkImages());
        assertEquals(WITH_NOTHING_SET, read.binding());
    }
}
