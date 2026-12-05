package dev.codespire.worker.pipeline;

import dev.codespire.contract.review.RuleFile;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which repository agents a review gets, read from the target branch (review agents, spec §1, increment 1). */
class RepoRuleFilesAgentsTest {

    private static final String JAVA = "---\npaths: [\"**/*.java\"]\n---\n- TEST java rule\n";

    private final RuleFilesFake fake = new RuleFilesFake();
    private final Map<String, String> files = fake.files;
    private final List<String> branchesRead = fake.branchesRead;
    private final List<String> branchesReadPaths = fake.branchesReadPaths;

    private static String agent(String name, String paths) {
        return "---\nkind: agent\nname: " + name + "\n" + (paths == null ? "" : "paths: [\"" + paths + "\"]\n")
                + "---\nTEST check " + name + ".\n";
    }

    @Test
    void agentsAreReadOnlyFromTheTargetBranch() {
        files.put(".codespire.d/db.md", agent("db", null));

        read(List.of("x"), false);

        assertTrue(branchesReadPaths.contains(".codespire.d/db.md"));
        assertTrue(branchesRead.stream().allMatch("TEST-main"::equals), branchesRead.toString());
    }

    @Test
    void aSelectedAgentFollowsTheRules() {
        files.put(".codespire.d/a-db.md", agent("db", "**/*.sql"));
        files.put(".codespire.d/b-java.md", JAVA);

        List<RuleFile> read = read(List.of("V1.sql", "A.java"), false);

        assertEquals(List.of(".codespire.d/b-java.md", ".codespire.d/a-db.md"), names(read));
        assertTrue(read.stream().allMatch(RuleFile::delivered));
        assertTrue(read.get(1).agent());
    }

    @Test
    void anAgentWhosePathsMatchNothingIsNamed() {
        files.put(".codespire.d/db.md", agent("db", "**/*.sql"));

        List<RuleFile> read = read(List.of("A.java"), false);

        assertEquals("not run: its paths match no changed file", read.getFirst().note());
    }

    @Test
    void aTruncatedDiffDoesNotSelectEveryAgent() {
        files.put(".codespire.d/db.md", agent("db", "**/*.sql"));
        files.put(".codespire.d/sql.md", "---\npaths: [\"**/*.sql\"]\n---\n- TEST sql rule\n");

        List<RuleFile> read = read(List.of("A.java"), true);

        assertEquals(List.of(".codespire.d/sql.md", ".codespire.d/db.md"), names(read));
        assertTrue(read.get(0).delivered());
        assertFalse(read.get(1).delivered());
    }

    @Test
    void aMalformedAgentIsSkippedNotRunAsARule() {
        files.put(".codespire.d/db.md", "---\nkind: agent\nname: db\nrun: both\n---\nTEST check.\n");

        List<RuleFile> read = read(List.of("x"), false);

        assertEquals(1, read.size());
        assertFalse(read.getFirst().delivered());
        assertEquals("not run: its agent header could not be read (run must be separate or combined)",
                read.getFirst().note());
    }

    @Test
    void anUnknownKindIsSkipped() {
        files.put(".codespire.d/x.md", "---\nkind: rule\n---\n- TEST rule\n");

        List<RuleFile> read = read(List.of("x"), false);

        assertFalse(read.getFirst().delivered());
        assertEquals("not read: the header kind \"rule\" is unknown (only agent is read)", read.getFirst().note());
    }

    @Test
    void aDuplicateNameSkipsBoth() {
        files.put(".codespire.d/a.md", agent("db", null));
        files.put(".codespire.d/b.md", agent("db", null));

        List<RuleFile> read = read(List.of("x"), false);

        assertEquals(List.of(".codespire.d/a.md", ".codespire.d/b.md"), names(read));
        assertTrue(read.stream().noneMatch(RuleFile::delivered));
        assertTrue(read.stream().allMatch(f -> f.note().equals("not run: another agent file has the name db")));
    }

    @Test
    void atMostFourAgents() {
        for (String name : List.of("f", "e", "d", "c", "b", "a")) {
            files.put(".codespire.d/" + name + ".md", agent(name, null));
        }

        List<RuleFile> read = read(List.of("x"), false);

        assertEquals(List.of(".codespire.d/a.md", ".codespire.d/b.md", ".codespire.d/c.md", ".codespire.d/d.md"),
                names(read.stream().filter(RuleFile::delivered).toList()));
        assertEquals(List.of(".codespire.d/e.md", ".codespire.d/f.md"),
                names(read.stream().filter(f -> !f.delivered()).toList()));
        assertTrue(read.stream().filter(f -> !f.delivered())
                .allMatch(f -> f.note().equals("not run: at most 4 repository agents run in one review")));
    }

    /** The cap follows the declared names, so renaming a file never swaps a reviewer (review of PR #500). */
    @Test
    void theCapFollowsDeclaredNamesNotFileNames() {
        files.put(".codespire.d/a.md", agent("z", null));
        files.put(".codespire.d/b.md", agent("a", null));
        files.put(".codespire.d/c.md", agent("b", null));
        files.put(".codespire.d/d.md", agent("c", null));
        files.put(".codespire.d/e.md", agent("d", null));

        List<RuleFile> read = read(List.of("x"), false);

        assertEquals(List.of(".codespire.d/b.md", ".codespire.d/c.md", ".codespire.d/d.md", ".codespire.d/e.md"),
                names(read.stream().filter(RuleFile::delivered).toList()));
        assertEquals(List.of(".codespire.d/a.md"), names(read.stream().filter(f -> !f.delivered()).toList()));
    }

    @Test
    void agentsComeAfterRulesInTheTotalBudget() {
        String big = "x".repeat(RepoRuleFiles.MAX_RULE_FILE_BYTES);
        for (int i = 0; i < 4; i++) {
            files.put(".codespire.d/r" + i + ".md", big);
        }
        files.put(".codespire.d/a-db.md", agent("db", null));

        List<RuleFile> read = read(List.of("x"), false);

        RuleFile db = read.stream().filter(f -> f.name().equals(".codespire.d/a-db.md")).findFirst().orElseThrow();
        assertFalse(db.delivered());
        assertTrue(read.stream().filter(f -> f.name().startsWith(".codespire.d/r")).allMatch(RuleFile::delivered));
    }

    private List<RuleFile> read(List<String> changed, boolean truncated) {
        return fake.read(changed, truncated);
    }

    private static List<String> names(List<RuleFile> rules) {
        return RuleFilesFake.names(rules);
    }
}
