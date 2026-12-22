package dev.codespire.arch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The run worker's {@code kindTest} takes its classes by name, and {@code test} leaves out the tag. A class with the tag
 * and another name would run in neither, and nothing would say so.
 */
class KindTestsAreNamedForTheirTaskTest {

    private static final String NAME_END = "OnKindIT";

    private static final Pattern KIND_TAG = Pattern.compile("^@Tag\\(\"kind\"\\)", Pattern.MULTILINE);

    private static final Path MODULE = Path.of(System.getProperty("spire.repoRoot"), "spire-run-worker");

    @Test
    void everyTaggedClassHasTheNameThatTheTaskTakes() throws IOException {
        List<String> tagged = taggedClasses();

        assertFalse(tagged.isEmpty(), "no class with @Tag(\"kind\") was found, so this test checks nothing");
        assertEquals(List.of(), tagged.stream().filter(name -> !name.endsWith(NAME_END)).toList(),
                "kindTest skips these classes in silence. End their names with " + NAME_END);
    }

    @Test
    void theTaskTakesThatName() throws IOException {
        String build = Files.readString(MODULE.resolve("build.gradle.kts"));

        assertTrue(build.contains("include(\"**/*" + NAME_END + ".class\")"),
                "kindTest takes other names now. Change NAME_END here with it");
    }

    private static List<String> taggedClasses() throws IOException {
        try (Stream<Path> files = Files.walk(MODULE.resolve("src/test/java"))) {
            return files.filter(file -> file.toString().endsWith(".java")).filter(KindTestsAreNamedForTheirTaskTest::isTagged)
                    .map(file -> file.getFileName().toString().replace(".java", "")).sorted().toList();
        }
    }

    private static boolean isTagged(Path file) {
        try {
            return KIND_TAG.matcher(Files.readString(file)).find();
        } catch (IOException unreadable) {
            throw new UncheckedIOException("Cannot read " + file, unreadable);
        }
    }
}
