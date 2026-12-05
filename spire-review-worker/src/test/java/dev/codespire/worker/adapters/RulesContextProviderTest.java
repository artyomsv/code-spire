package dev.codespire.worker.adapters;

import dev.codespire.contract.port.ScmType;
import dev.codespire.contract.review.ContextContribution;
import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.review.ContextRequest;
import dev.codespire.contract.review.ContribStatus;
import dev.codespire.contract.review.RuleFile;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The repository's own rule files, contributed as RULE context (EVENT-MODEL S4, review quality increment 4a). */
class RulesContextProviderTest {

    private static final RepoRef REPO = new RepoRef("sandbox", "demo-repo");

    private final RulesContextProvider provider = new RulesContextProvider();

    /** A message from before rule files existed still delivers its {@code repoRules} as {@code .codespire}. */
    @Test
    void contributesTheLegacyRulesTextAsTheMainRuleFile() {
        String rules = "Money is always in millicents.\nNever use var in Java.";

        ContextContribution contribution = provider.contribute(request(rules)).toCompletableFuture().join();

        assertEquals(ContribStatus.OK, contribution.status());
        assertEquals(RulesContextProvider.SOURCE, contribution.source());
        ContextItem item = contribution.items().get(0);
        assertEquals(ContextItem.RULE, item.kind());
        assertEquals(".codespire", item.title());
        assertTrue(item.body().contains("millicents"));
        assertNull(item.uri(), "rules have no external address to link to");
    }

    /**
     * Most repositories have no rules file, and that is not a miss — reporting ERROR would put a row
     * on the timeline and in {@code missingSources} for every repository that never opted in.
     */
    @Test
    void reportsEmptyRatherThanErrorWhenTheRepositoryHasNoRules() {
        ContextContribution contribution = provider.contribute(request(null)).toCompletableFuture().join();

        assertEquals(ContribStatus.EMPTY, contribution.status());
        assertTrue(contribution.items().isEmpty());
        assertFalse(provider.supports(request(null)));
        assertFalse(provider.supports(request("   ")), "a whitespace-only file is no rules at all");
    }

    /** Each rule file is its own item, in the diff worker's order, and an undelivered one is named with its reason. */
    @Test
    void contributesOneItemPerRuleFileInOrder() {
        ContextRequest request = request("TEST legacy").withRuleFiles(List.of(
                RuleFile.of(".codespire.d/java.md", "---\nblocking: true\n---\nTEST java"),
                RuleFile.of(".codespire", "TEST main"),
                RuleFile.notDelivered(".codespire.d/huge.md", "TEST too large")));

        List<ContextItem> items = provider.contribute(request).toCompletableFuture().join().items();

        assertEquals(List.of(".codespire.d/java.md", ".codespire", ".codespire.d/huge.md"),
                items.stream().map(ContextItem::title).toList());
        assertEquals(List.of(ContextItem.RULE, ContextItem.RULE, ContextItem.RULE_NOT_DELIVERED),
                items.stream().map(ContextItem::kind).toList());
        assertTrue(items.get(0).body().contains("blocking: true"), "the header travels with the text");
        assertEquals("TEST too large", items.get(2).body());
    }

    /** A repository agent file is an AGENT item, never a RULE one (review agents, spec §1). */
    @Test
    void anAgentFileIsAnAgentItem() {
        ContextRequest request = request("TEST legacy").withRuleFiles(List.of(
                RuleFile.of(".codespire.d/db.md", "---\nkind: agent\nname: db\n---\nTEST check")));

        ContextItem item = provider.contribute(request).toCompletableFuture().join().items().getFirst();

        assertEquals(ContextItem.AGENT, item.kind());
        assertEquals(".codespire.d/db.md", item.title());
        assertTrue(item.body().contains("name: db"), "the header travels with the text");
    }

    /** A large file is no longer clipped here: the review budgets the rules and cuts at file boundaries. */
    @Test
    void aLargeRulesFileIsNotClippedHere() {
        String large = "R".repeat(20_000);

        ContextItem item = provider.contribute(request(large)).toCompletableFuture().join().items().get(0);

        assertEquals(large, item.body());
    }

    private static ContextRequest request(String rules) {
        return new ContextRequest("review::sandbox/demo-repo#7", REPO, 7, "abc123",
                Set.of(), Set.of(), ScmType.GITHUB, rules);
    }
}
