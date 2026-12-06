package dev.codespire.llm;

import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.review.RepoAgent;
import dev.codespire.contract.scm.FilePatch;
import dev.codespire.diff.UnifiedDiffParser;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/** A separate agent's slice of the diff and of the rules (review agents spec §4, increment 2). */
class AgentDiffSliceTest {

    static final String TWO_AREAS = """
            diff --git a/db/V1.sql b/db/V1.sql
            --- a/db/V1.sql
            +++ b/db/V1.sql
            @@ -1,2 +1,2 @@
             keep
            -old TEST-DB-LINE
            +new TEST-DB-LINE
            diff --git a/web/a.ts b/web/a.ts
            --- a/web/a.ts
            +++ b/web/a.ts
            @@ -1,2 +1,2 @@
             keep
            -old TEST-WEB-LINE
            +new TEST-WEB-LINE
            """;

    private static final String RENAME = """
            diff --git a/db/migration/V1.sql b/sql/V1.sql
            similarity index 90%
            rename from db/migration/V1.sql
            rename to sql/V1.sql
            --- a/db/migration/V1.sql
            +++ b/sql/V1.sql
            @@ -1,2 +1,2 @@
             keep
            -old
            +new
            """;

    static RepoAgent agent(String name, String glob) {
        return RepoAgent.parse(".codespire.d/" + name + ".md", "---\nkind: agent\nname: " + name + "\n"
                + (glob == null ? "" : "paths: [\"" + glob + "\"]\n") + "---\nTEST check " + name + ".");
    }

    @Test
    void matchesNewAndOldPaths() {
        List<FilePatch> renamed = UnifiedDiffParser.parse(RENAME);

        assertEquals(1, AgentDiffSlice.of(renamed, agent("migrations", "db/migration/**")).size(), "old path");
        assertEquals(1, AgentDiffSlice.of(renamed, agent("sql", "sql/**")).size(), "new path");
        assertEquals(0, AgentDiffSlice.of(renamed, agent("web", "web/**")).size());
    }

    @Test
    void noPathsIsTheWholeDiff() {
        List<FilePatch> patches = UnifiedDiffParser.parse(TWO_AREAS);

        assertSame(patches, AgentDiffSlice.of(patches, agent("all", null)));
        assertSame(patches, AgentDiffSlice.of(patches, null), "a built-in agent reads every patch");
    }

    @Test
    void sliceKeepsOnlyMatchingPatches() {
        List<FilePatch> slice = AgentDiffSlice.of(UnifiedDiffParser.parse(TWO_AREAS), agent("db", "db/**"));

        assertEquals(List.of("db/V1.sql"), slice.stream().map(FilePatch::newPath).toList());
    }

    @Test
    void rulesForKeepsMainAndMatchingRules() {
        ContextItem main = new ContextItem(ContextItem.RULE, ".codespire", "- TEST main rule", null);
        ContextItem web = new ContextItem(ContextItem.RULE, ".codespire.d/web.md",
                "---\npaths: [\"web/**\"]\n---\n- TEST web rule", null);
        ContextItem db = new ContextItem(ContextItem.RULE, ".codespire.d/db.md",
                "---\npaths: [\"db/**\"]\n---\n- TEST db rule", null);
        ContextItem ticket = new ContextItem("ISSUE", "TEST-1", "TEST ticket", null);

        List<ContextItem> kept = AgentDiffSlice.rulesFor(List.of(main, web, db, ticket), List.of("db/V1.sql"));

        assertEquals(List.of(main, db, ticket), kept);
    }
}
