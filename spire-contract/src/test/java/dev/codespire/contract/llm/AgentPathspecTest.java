package dev.codespire.contract.llm;

import dev.codespire.contract.review.RepoAgent;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Review agents, increment 3, Decision 4: a separate agent's globs as a git pathspec, only when plain. */
class AgentPathspecTest {

    /** Globs whose git meaning is the selection's, as written in a header (some not yet normalized). */
    private static final List<String> KEPT = List.of("/src/**", "./db/**", "**/*.sql", "db/**", "*.sql",
            "db/migration/**", "src/*/B.java", "**/db/**", "a/**/V5.sql", "?4.sql");

    private static final List<String> PATHS = List.of("src/A.java", "SRC/a/B.JAVA", "src/a/b/B.java", "db/V1.sql",
            "db/migration/V2.sql", "DB/x/y/V3.SQL", "V4.sql", "a/db/V5.sql", "a/V5.sql", "README.md", "dbx/V6.sql",
            "src");

    @Test
    void joinsSafeGlobs() {
        assertEquals(Optional.of(" -- ':(glob,icase)db/migration/**' ':(glob,icase)*.sql'"),
                AgentPathspec.of(List.of("db/migration/**", "*.sql")));
    }

    /**
     * Review of PR #506 (mole): the agent is selected ignoring case, so its diff must ignore case too, or a mixed-case
     * path that selected it would be left out of its diff.
     */
    @Test
    void aMixedCasePathThatSelectsTheAgentIsInItsDiff() {
        RepoAgent agent = agent("db/**");

        assertTrue(agent.matchesAny(List.of("DB/migration/V1.sql")), "the agent is selected ignoring case");
        assertEquals(Optional.of(" -- ':(glob,icase)db/**'"), AgentPathspec.of(agent.paths()),
                "so its git pathspec ignores case too");
    }

    /** Review of PR #506 (M-1): git reads a leading slash as an absolute path, so the glob is normalized first. */
    @Test
    void aGlobIsNormalizedAsSelectionNormalizesIt() {
        assertEquals(Optional.of(" -- ':(glob,icase)src/**'"), AgentPathspec.of(List.of("/src/**")));
        assertEquals(Optional.of(" -- ':(glob,icase)db/**'"), AgentPathspec.of(List.of("./db/**")));
        assertEquals(Optional.of(" -- ':(glob,icase)**/*.sql' ':(glob,icase)db/**'"),
                AgentPathspec.of(List.of("**/*.sql", "db/**")));
    }

    /**
     * Review of PR #506 (M-1): an embedded {@code **} crosses folders in selection and not in git, so the agent would
     * miss changes it was chosen for; such a glob, and any other git reads differently, falls back to the whole diff.
     */
    @Test
    void aGlobGitReadsDifferentlyFallsBackToTheWholeDiff() {
        assertTrue(agent("src/**.java").matchesAny(List.of("src/a/B.java")), "selection crosses folders");
        assertFalse(gitMatches("src/**.java", "src/a/B.java"), "git does not");
        for (String glob : List.of("src/**.java", "a**b", "src/***/x", "**.sql", "db/", "pom.xml", "a//b*",
                "src/../x*", "./")) {
            assertEquals(Optional.empty(), AgentPathspec.of(List.of(glob)), glob);
        }
    }

    /** Every glob kept selects, by git's glob rules, exactly the paths {@code RepoAgent.matchesAny} selects. */
    @Test
    void everyKeptGlobSelectsWhatTheAgentIsChosenFor() {
        for (String glob : KEPT) {
            String pathspec = AgentPathspec.translated(glob).orElseThrow(() -> new AssertionError(glob));
            for (String path : PATHS) {
                assertEquals(agent(glob).matchesAny(List.of(path)), gitMatches(pathspec, path), glob + " on " + path);
            }
        }
    }

    @Test
    void anUnsafeGlobFallsBackToTheWholeDiff() {
        assertEquals(Optional.empty(), AgentPathspec.of(List.of("db/**", "a b/**")));
        assertEquals(Optional.empty(), AgentPathspec.of(List.of("x'/**")));
        assertEquals(Optional.empty(), AgentPathspec.of(List.of("$(id)/**")));
    }

    @Test
    void noGlobsIsNoPathspec() {
        assertEquals(Optional.of(""), AgentPathspec.of(List.of()));
    }

    private static RepoAgent agent(String glob) {
        RepoAgent agent = RepoAgent.parse(".codespire.d/db.md",
                "---\nkind: agent\nname: db\npaths: [\"" + glob + "\"]\n---\nTEST check the migrations.");
        assertEquals(List.of(glob), agent.paths(), "the header kept the glob");
        return agent;
    }

    /**
     * Git's {@code :(glob,icase)} pathspec, after gitglossary "glob": {@code *} and {@code ?} do not cross a slash, a
     * leading {@code **}{@code /} and a {@code /**}{@code /} match zero or more folders, a trailing {@code /**} matches
     * everything inside, any other {@code **} is a plain {@code *}, and a pathspec with no wildcard also matches
     * everything under a folder of that name.
     */
    private static boolean gitMatches(String pathspec, String path) {
        if (!pathspec.contains("*") && !pathspec.contains("?")) {
            return path.equalsIgnoreCase(pathspec) || path.toLowerCase().startsWith(pathspec.toLowerCase() + "/");
        }
        String[] segments = pathspec.split("/", -1);
        StringBuilder re = new StringBuilder();
        for (int i = 0; i < segments.length; i++) {
            boolean last = i == segments.length - 1;
            if (segments[i].equals("**")) {
                re.append(last ? (i == 0 ? ".*" : ".+") : "(?:[^/]+/)*");
            } else {
                re.append(segments[i].replace(".", "\\.").replaceAll("\\*+", "[^/]*").replace("?", "[^/]"))
                        .append(last ? "" : "/");
            }
        }
        return Pattern.compile(re.toString(), Pattern.CASE_INSENSITIVE).matcher(path).matches();
    }
}
