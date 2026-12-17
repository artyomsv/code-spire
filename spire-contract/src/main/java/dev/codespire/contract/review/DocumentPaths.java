package dev.codespire.contract.review;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Which changed files are documents: text for people, whose findings do not hold a pull request (severity ladder, spec
 * section 2). A text file that changes how software or an agent behaves is not one. The worker's scope and the
 * orchestrator's count both ask here, so they never disagree.
 */
public final class DocumentPaths {

    private static final List<String> EXTENSIONS = List.of(".md", ".mdx", ".adoc", ".rst", ".txt");

    /** Files an agent, a build or a web server reads, by name. */
    private static final Set<String> BEHAVIOUR_FILES = Set.of("claude.md", "agents.md", "gemini.md", "skill.md",
            "copilot-instructions.md", "cmakelists.txt", "robots.txt");

    /** Python's dependency files: {@code requirements.txt}, {@code requirements-dev.txt}, {@code constraints.txt}. */
    private static final Pattern DEPENDENCIES = Pattern.compile("(requirements|constraints)[^/]*\\.txt");

    /** Folders whose text files software reads: prompts, packaged resources and test data. */
    private static final List<String> BEHAVIOUR_FOLDERS = List.of("/prompts/", "/src/main/resources/",
            "/src/test/resources/", "/fixtures/", "/__fixtures__/", "/testdata/");

    private DocumentPaths() {
    }

    /** Whether {@code path} is a document; null is not. */
    public static boolean isDocument(String path) {
        if (path == null) {
            return false;
        }
        String rooted = "/" + path.toLowerCase(Locale.ROOT);
        String name = rooted.substring(rooted.lastIndexOf('/') + 1);
        return EXTENSIONS.stream().anyMatch(name::endsWith)
                && !BEHAVIOUR_FILES.contains(name)
                && !rooted.contains("/.") // .github, .cursor, .claude, .codespire.md: a dot name is configuration
                && !DEPENDENCIES.matcher(name).matches()
                && BEHAVIOUR_FOLDERS.stream().noneMatch(rooted::contains);
    }
}
