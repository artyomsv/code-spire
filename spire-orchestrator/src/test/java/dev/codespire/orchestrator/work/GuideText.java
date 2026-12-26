package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** The text of a document of this repository, and the SQL in it. */
record GuideText(String text) {

    private static final Pattern BLOCK = Pattern.compile("^ *```sql\\n(.*?)^ *```$", Pattern.MULTILINE | Pattern.DOTALL);

    static GuideText of(String file) throws IOException {
        return new GuideText(Files.readString(repositoryRoot().resolve(file)).replace("\r\n", "\n"));
    }

    GuideText part(String from, String to) {
        int start = text.indexOf(from);
        int end = text.indexOf(to, start);
        assertTrue(start >= 0 && end > start, "The document has no part from \"" + from + "\" to \"" + to + "\"");
        return new GuideText(text.substring(start, end));
    }

    /** With a name of the test in the place of {@code <lost>}. */
    List<String> blocks(String lost) {
        return BLOCK.matcher(text).results().map(block -> block.group(1).replace("<lost>", lost)).toList();
    }

    static List<String> statements(String block) {
        String code = String.join("\n", block.lines().filter(line -> !line.strip().startsWith("--")).toList());
        List<String> found = new ArrayList<>();
        StringBuilder statement = new StringBuilder();
        for (String part : code.split(";")) {
            statement.append(part);
            if (isInsideDollarQuotes(statement)) {
                statement.append(';');
            } else {
                found.add(statement.toString().strip());
                statement.setLength(0);
            }
        }
        return found.stream().filter(one -> !one.isEmpty()).toList();
    }

    /** A {@code DO} block has semicolons of its own. */
    private static boolean isInsideDollarQuotes(CharSequence text) {
        return Pattern.compile("$$", Pattern.LITERAL).matcher(text).results().count() % 2 == 1;
    }

    static Path repositoryRoot() throws IOException {
        Path candidate = Path.of("").toRealPath();
        while (candidate != null && !Files.exists(candidate.resolve("deploy/README.md"))) {
            candidate = candidate.getParent();
        }
        if (candidate == null) {
            throw new IllegalStateException("No deploy/README.md above " + Path.of("").toRealPath());
        }
        return candidate;
    }
}
