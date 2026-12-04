package dev.codespire.llm;

import dev.codespire.contract.review.ContextItem;
import dev.codespire.diff.TokenBudget;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The rule files fitted to their budget at file boundaries (review quality increment 4a). */
class RuleSelectionTest {

    private static ContextItem rule(String name, String text) {
        return new ContextItem(ContextItem.RULE, name, text, null);
    }

    @Test
    void everyFileFitsInOrderWithItsName() {
        RuleSelection selection = RuleSelection.byFile(List.of(rule(".codespire.d/a.md", "TEST a"),
                new ContextItem("JIRA_TICKET", "TEST-1", "not a rule", null), rule(".codespire", "TEST main")), 6_000);

        assertEquals("### .codespire.d/a.md\nTEST a\n\n### .codespire\nTEST main", selection.text());
        assertEquals(List.of(".codespire.d/a.md", ".codespire"), selection.delivered());
        assertFalse(selection.cut());
        assertTrue(selection.notes().isEmpty(), selection.notes().toString());
    }

    @Test
    void aFileThatDoesNotFitIsLeftOutWholeAndNamed() {
        String big = "word ".repeat(4_000);
        RuleSelection selection = RuleSelection.byFile(List.of(rule(".codespire.d/a.md", "TEST a"),
                rule(".codespire.d/big.md", big), rule(".codespire.d/c.md", "TEST c")), 500);

        assertEquals(List.of(".codespire.d/a.md", ".codespire.d/c.md"), selection.delivered(),
                "a later file that fits still goes in");
        assertTrue(selection.cut());
        assertFalse(selection.text().contains("word"), "never half a file");
        assertTrue(TokenBudget.estimateTokens(selection.text()) <= 500);
        assertEquals(List.of("`.codespire.d/big.md` was not sent: the rules budget for this review was full."),
                selection.notes());
    }

    @Test
    void aFileNotDeliveredIsNamedWithItsReason() {
        RuleSelection selection = RuleSelection.byFile(List.of(new ContextItem(ContextItem.RULE_NOT_DELIVERED,
                ".codespire.d/huge.md", "not read: a rule file is at most 32 KiB", null)), 6_000);

        assertEquals("", selection.text());
        assertFalse(selection.cut(), "a fetch limit is not a budget cut");
        assertEquals(List.of("`.codespire.d/huge.md` was not read: a rule file is at most 32 KiB."), selection.notes());
    }

    @Test
    void aMalformedHeaderIsNamedButTheFileIsSent() {
        RuleSelection selection = RuleSelection.byFile(List.of(
                rule(".codespire.d/odd.md", "---\npaths: [\"*.{ts,tsx}\"]\n---\nTEST rule")), 6_000);

        assertEquals(List.of(".codespire.d/odd.md"), selection.delivered());
        assertEquals(1, selection.notes().size());
        assertTrue(selection.notes().getFirst().contains("not blocking"), selection.notes().toString());
    }

    /** Only a sent folder file whose header reads blocking counts (4b). */
    @Test
    void onlyASentFileWithABlockingHeaderIsBlocking() {
        List<ContextItem> context = List.of(
                rule(".codespire.d/secrets.md", "---\nblocking: true\n---\n- TEST"),
                rule(".codespire.d/unsent.md", "---\nblocking: true\n---\n- TEST"),
                rule(".codespire.d/odd.md", "---\nblocking: true\npaths: [\"*.{a,b}\"]\n---\n- TEST"),
                rule(".codespire.d/plain.md", "- TEST"),
                rule(".codespire", "---\nblocking: true\n---\n- TEST"));

        assertEquals(java.util.Set.of(".codespire.d/secrets.md"), RuleSelection.blockingAmong(context,
                List.of(".codespire.d/secrets.md", ".codespire.d/odd.md", ".codespire.d/plain.md", ".codespire")));
    }

    @Test
    void aBacktickInAFileNameCannotEndTheCodeSpan() {
        assertEquals("`a'b.md`", RuleSelection.code("a`b.md"));
    }
}
