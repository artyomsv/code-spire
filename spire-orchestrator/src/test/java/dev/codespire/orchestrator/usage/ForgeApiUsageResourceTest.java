package dev.codespire.orchestrator.usage;

import dev.codespire.orchestrator.usage.ForgeApiSourceLabels.Directory;
import dev.codespire.orchestrator.usage.ForgeApiSourceLabels.KnownAccount;
import dev.codespire.orchestrator.usage.ForgeApiSourceLabels.KnownContextProvider;
import dev.codespire.orchestrator.usage.ForgeApiUsageResource.Account;
import dev.codespire.orchestrator.usage.ForgeApiUsageResource.Bucket;
import dev.codespire.orchestrator.usage.ForgeApiUsageResource.ForgeApiUsage;
import dev.codespire.orchestrator.usage.ForgeApiUsageStore.LimitRow;
import dev.codespire.orchestrator.usage.ForgeApiUsageStore.UsageRow;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The answer is assembled from stored rows and the known accounts with no database. */
class ForgeApiUsageResourceTest {

    private static final Instant NOW = Instant.parse("2026-12-19T10:00:00Z");
    private static final String HOST = "api.example.invalid";
    private static final String MOLE = "scm|" + HOST + "|TEST-100";
    private static final String BEAVER = "scm|" + HOST + "|TEST-200";
    private static final String GONE = "scm|" + HOST + "|TEST-999";
    private static final String ISSUES = "context|" + HOST + "|TEST-provider";
    private static final String UNKNOWN = "unidentified|" + HOST;
    private static final String PULL = "/repos/{}/{}/pulls/{}";
    private static final String FILES = "/repos/{}/{}/pulls/{}/files";

    private static final Directory DIRECTORY = new Directory(
            List.of(new KnownAccount("TEST-id-mole-eu", "mole-eu", HOST, "TEST-100"),
                    new KnownAccount("TEST-id-mole", "mole", HOST, "TEST-100"),
                    new KnownAccount("TEST-id-beaver", "beaver", HOST, "TEST-200"),
                    new KnownAccount("TEST-id-other-host", "elsewhere", "ghe.example.invalid", "TEST-100")),
            List.of(new KnownContextProvider("TEST-provider", "GitHub Issues")));

    private static LimitRow core(String source, long remaining, Instant resetAt) {
        return new LimitRow(source, "core", 5000, remaining, 5000 - remaining, resetAt, NOW.minusSeconds(30));
    }

    private static ForgeApiUsage assemble(List<UsageRow> usage, List<LimitRow> limits) {
        return new ForgeApiUsageResource.Stored(NOW, usage, limits).answer("24h", DIRECTORY);
    }

    private static Account only(ForgeApiUsage answer) {
        assertEquals(1, answer.accounts().size());
        return answer.accounts().getFirst();
    }

    @Test
    void anAccountIsShownByItsBotHandleAndByItsNameOnlyWithoutOne() {
        assertEquals("TEST-bot-mole", ForgeApiSourceLabels.shownName("TEST-forge", " TEST-bot-mole "));
        assertEquals("TEST-forge", ForgeApiSourceLabels.shownName("TEST-forge", " "));
        assertEquals("TEST-forge", ForgeApiSourceLabels.shownName("TEST-forge", null));
    }

    @Test
    void twoAccountsOfOneBotUserShowItsHandleOnce() {
        ForgeApiSourceLabels.Directory sameBot = new ForgeApiSourceLabels.Directory(
                List.of(new KnownAccount("TEST-id-a", "TEST-bot-mole", HOST, "TEST-100"),
                        new KnownAccount("TEST-id-b", "TEST-bot-mole", HOST, "TEST-100")), List.of());

        ForgeApiSourceLabels.Owner owner = sameBot.ownerOf("scm|" + HOST + "|TEST-100");

        assertEquals("TEST-bot-mole", owner.label());
        assertEquals(List.of("TEST-id-a", "TEST-id-b"), owner.accountIds());
    }

    @Test
    void nothingStoredIsEmptyLists() {
        ForgeApiUsage answer = assemble(List.of(), List.of());

        assertTrue(answer.accounts().isEmpty());
        assertTrue(answer.requestTypes().isEmpty());
        assertEquals(NOW, answer.asOf());
        assertEquals("24h", answer.period());
    }

    @Test
    void twoAccountsOnOneGitHubUserAreOneSourceWithBothNames() {
        Account account = only(assemble(List.of(new UsageRow(MOLE, "GET", PULL, 3, 0)), List.of()));

        assertEquals("mole, mole-eu", account.label());
        assertEquals("scm", account.kind());
        assertEquals(List.of("TEST-id-mole", "TEST-id-mole-eu"), account.accountIds());
    }

    @Test
    void anAccountOnAnotherHostIsNotThisSource() {
        Account account = only(assemble(List.of(new UsageRow(MOLE, "GET", PULL, 3, 0)), List.of()));

        assertFalse(account.accountIds().contains("TEST-id-other-host"));
    }

    @Test
    void aSourceThatMapsToNothingIsARemovedAccount() {
        Account account = only(assemble(List.of(new UsageRow(GONE, "GET", PULL, 3, 0)), List.of()));

        assertEquals("Removed account (TEST-999)", account.label());
        assertTrue(account.accountIds().isEmpty());
    }

    @Test
    void aContextSourceHasItsProvidersName() {
        Account account = only(assemble(List.of(new UsageRow(ISSUES, "GET", PULL, 3, 0)), List.of()));

        assertEquals("GitHub Issues", account.label());
        assertEquals("context", account.kind());
    }

    @Test
    void anUnidentifiedSourceHasCountsAndNoBuckets() {
        Account account = only(assemble(List.of(new UsageRow(UNKNOWN, "GET", "/user", 4, 1)), List.of()));

        assertEquals("Unidentified", account.label());
        assertEquals("unidentified", account.kind());
        assertTrue(account.buckets().isEmpty());
        assertEquals(4, account.calls());
        assertEquals(1, account.limitedCalls());
    }

    @Test
    void aLiveBucketShowsTheForgesNumbers() {
        Account account = only(assemble(List.of(), List.of(core(BEAVER, 4760, NOW.plusSeconds(600)))));

        assertEquals(List.of(new Bucket("core", 5000, 240L, 4760L, NOW.plusSeconds(600), NOW.minusSeconds(30), false)),
                account.buckets());
        assertEquals(0, account.calls());
    }

    @Test
    void aBucketPastItsResetIsStaleAndShowsNoOldNumbers() {
        Bucket bucket = only(assemble(List.of(), List.of(core(BEAVER, 10, NOW.minusSeconds(60)))))
                .buckets().getFirst();

        assertTrue(bucket.stale());
        assertNull(bucket.used());
        assertNull(bucket.remaining());
        assertEquals(5000, bucket.limit());
    }

    @Test
    void aBucketThatResetsThisInstantIsStale() {
        assertTrue(only(assemble(List.of(), List.of(core(BEAVER, 10, NOW)))).buckets().getFirst().stale());
    }

    @Test
    void requestTypesAreSummedPerSourceAndSortedByTotal() {
        ForgeApiUsage answer = assemble(List.of(new UsageRow(MOLE, "GET", PULL, 3, 0),
                new UsageRow(BEAVER, "GET", PULL, 1, 1), new UsageRow(MOLE, "GET", FILES, 10, 2),
                new UsageRow(MOLE, "POST", PULL, 2, 0)), List.of());

        assertEquals(List.of(
                new ForgeApiUsageResource.RequestType("GET", FILES, Map.of(MOLE, 10L), 2),
                new ForgeApiUsageResource.RequestType("GET", PULL, Map.of(MOLE, 3L, BEAVER, 1L), 1),
                new ForgeApiUsageResource.RequestType("POST", PULL, Map.of(MOLE, 2L), 0)), answer.requestTypes());
        assertEquals(List.of("beaver", "mole, mole-eu"), answer.accounts().stream().map(Account::label).toList());
    }
}
