package dev.codespire.orchestrator.factory;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The keys a factory run may call the model with, and the order they are handed out in (FR-F12).
 *
 * <p>The pool exists because a run's failure mode is exhaustion: an agent works for an hour and can
 * run a key's quota out mid-run, and the runs behind it must not queue up behind a dead credential.
 * Its two exhaustion states are the part worth testing hardest — a rate limit is a promise that
 * capacity returns, a rejection is an answer that it will not, and collapsing them means either
 * retrying a dead key for ever or treating a five-minute pause as permanent.
 */
@QuarkusTest
class HarnessCredentialPoolTest {

    @Inject
    HarnessCredentialPool pool;

    @Inject
    ProviderKeys keys;

    @Inject
    SeatRestStore rests;

    @Inject
    DataSource dataSource;

    /**
     * Only this suite's members are enabled, so a selection assertion is about what this test put in
     * the pool. Disabled rather than deleted: another suite's run rows hold their members by foreign
     * key, and a DELETE here would fail — which is the schema keeping a finished run's attribution
     * from vanishing with the key.
     */
    @BeforeEach
    void onlyOurMembers() {
        sql("UPDATE harness_credential SET enabled = FALSE");
    }

    /**
     * Leave no exhausted pool behind.
     *
     * <p>A test ending with one enabled, rejected member raises a global
     * {@code HARNESS_POOL_EXHAUSTED} row for every suite that runs afterwards. Nothing resets it,
     * and today every attention assertion in this codebase is a {@code hasItem} — so the first
     * strict-count assertion anyone adds goes flaky by class ordering.
     */
    @AfterEach
    void leaveNoExhaustedPool() {
        sql("UPDATE harness_credential SET enabled = FALSE");
    }

    private UUID member(String suffix) {
        return TestPoolKeys.add("TEST-pool-" + suffix + "-" + UUID.randomUUID(), "openai", "TEST-agent-key-" + suffix);
    }

    private HarnessCredentialPool.MemberView view(UUID id) {
        return pool.list().stream().filter(m -> m.id().equals(id)).findFirst().orElseThrow();
    }

    private UUID chosen() {
        return assertInstanceOf(HarnessCredentialPool.Selection.Chosen.class, AnyKeyKind.select(pool)).member().id();
    }

    /**
     * Rotation is by REST, not by recency of use.
     *
     * <p>Ordering by use alone would send the next run straight back at the key that just ran out.
     * A member that was exhausted an hour ago is a better bet than one exhausted a minute ago, and a
     * member that has never been exhausted is the best bet of all.
     */
    @Test
    void theLeastRecentlyExhaustedMemberIsChosen() {
        UUID exhaustedLongAgo = member("old");
        UUID exhaustedRecently = member("recent");
        // Both have recovered, so both are selectable, and the two orderings are set to DISAGREE:
        // by rest the answer is exhaustedLongAgo, by use it is exhaustedRecently. A mutation proved
        // this necessary — with both last_used_at left NULL, ordering by use alone is a tie that
        // Postgres broke the way this test expected, so the assertion held with the rest ordering
        // deleted and proved nothing at all.
        sql("UPDATE harness_credential SET exhausted_at = now() - interval '2 hours',"
                + " last_used_at = now() - interval '1 minute' WHERE id = '" + exhaustedLongAgo + "'");
        sql("UPDATE harness_credential SET exhausted_at = now() - interval '1 minute',"
                + " last_used_at = now() - interval '2 hours' WHERE id = '" + exhaustedRecently + "'");

        assertEquals(exhaustedLongAgo, chosen(),
                "the member rested longest is the one handed out, not the one used least recently");
    }

    @Test
    void aMemberThatHasNeverBeenExhaustedIsPreferredToOneThatHas() {
        UUID everExhausted = member("used-up");
        UUID fresh = member("fresh");
        // Again set so the two orderings disagree: the never-exhausted member is the MORE recently
        // used one, so only the rest ordering picks it.
        sql("UPDATE harness_credential SET exhausted_at = now() - interval '3 hours',"
                + " last_used_at = now() - interval '3 hours' WHERE id = '" + everExhausted + "'");
        sql("UPDATE harness_credential SET last_used_at = now() - interval '1 minute' WHERE id = '"
                + fresh + "'");

        assertEquals(fresh, chosen());
    }

    /**
     * The two states differ in exactly one thing that matters: whether anything brings the member
     * back without an operator.
     */
    @Test
    void rateLimitedAndRejectedAreDifferentStates() {
        UUID rateLimited = member("limited");
        TestPoolKeys.markRateLimited(rateLimited, Instant.now().plus(1, ChronoUnit.HOURS));
        assertInstanceOf(HarnessCredentialPool.Selection.Resting.class, AnyKeyKind.select(pool),
                "a rate limit is a promise: the pool says when capacity returns");

        sql("UPDATE harness_credential SET enabled = FALSE");
        UUID rejected = member("refused");
        TestPoolKeys.markRejected(rejected);
        assertInstanceOf(HarnessCredentialPool.Selection.AllRejected.class, AnyKeyKind.select(pool),
                "a rejection is an answer: nothing returns, and the refusal must not quote a time");
    }

    @Test
    void aRateLimitedMemberReturnsWhenItsWindowPasses() {
        UUID id = member("returning");
        TestPoolKeys.markRateLimited(id, Instant.now().plus(1, ChronoUnit.HOURS));
        assertInstanceOf(HarnessCredentialPool.Selection.Resting.class, AnyKeyKind.select(pool));

        // The window passes. Nothing runs, nothing is cleared -- the pool heals itself, which is the
        // whole difference between this state and a rejection.
        sql("UPDATE harness_credential SET rate_limited_until = now() - interval '1 minute' WHERE id = '"
                + id + "'");

        assertEquals(id, chosen());
    }

    /**
     * A rejected key stays out until an operator acts, and the reason is money: rotating onto it
     * spends one paid run per attempt to rediscover it is dead.
     */
    @Test
    void aRejectedMemberIsNotRetriedUntilAnOperatorActs() {
        UUID id = member("dead");
        TestPoolKeys.markRejected(id);

        assertInstanceOf(HarnessCredentialPool.Selection.AllRejected.class, AnyKeyKind.select(pool));
        // No amount of time brings it back -- there is no expiry column to age out.
        sql("UPDATE harness_credential SET rejected_at = now() - interval '30 days' WHERE id = '" + id + "'");
        assertInstanceOf(HarnessCredentialPool.Selection.AllRejected.class, AnyKeyKind.select(pool));

        assertTrue(pool.clearRejection(id), "the operator's action is the only way back");
        assertEquals(id, chosen());
    }

    @Test
    void clearingAMemberThatWasNeverRejectedChangesNothing() {
        // The half that keeps the operator action from being unconditional: it must report that it
        // found nothing to clear rather than answering success for a healthy member.
        UUID healthy = member("healthy");

        assertFalse(pool.clearRejection(healthy));
    }

    /**
     * An exhausted pool says WHICH kind of exhausted, because the three answers need three different
     * actions — wait, replace a key, or configure one at all.
     */
    @Test
    void exhaustingThePoolIsAFirstClassRefusalNamingWhatToDo() {
        assertInstanceOf(HarnessCredentialPool.Selection.Empty.class, AnyKeyKind.select(pool),
                "no members at all is 'configure one', not 'wait'");

        UUID resting = member("resting");
        UUID dead = member("dead");
        TestPoolKeys.markRateLimited(resting, Instant.now().plus(30, ChronoUnit.MINUTES));
        TestPoolKeys.markRejected(dead);

        HarnessCredentialPool.Selection selection = AnyKeyKind.select(pool);
        HarnessCredentialPool.Selection.Resting rest =
                assertInstanceOf(HarnessCredentialPool.Selection.Resting.class, selection,
                        "a mixed pool reports the recoverable half: capacity DOES return, and an "
                                + "operator told only 'all rejected' would replace keys unnecessarily");
        assertTrue(rest.capacityReturnsAt().isAfter(Instant.now()));
    }

    @Test
    void aRejectedMemberIsNeverHandedOutWhileAHealthyOneExists() {
        UUID dead = member("dead");
        UUID healthy = member("healthy");
        TestPoolKeys.markRejected(dead);
        // The rejected member is made the one the ROTATION would otherwise prefer, so only the
        // exclusion can produce the expected answer. A mutation proved this necessary: a refusal
        // stamps exhausted_at, so with both left as they were the rest ordering picked `healthy`
        // whether or not rejected members were filtered out, and the test held with the filter
        // deleted from select().
        sql("UPDATE harness_credential SET exhausted_at = NULL WHERE id = '" + dead + "'");
        sql("UPDATE harness_credential SET exhausted_at = now() - interval '1 minute' WHERE id = '"
                + healthy + "'");

        assertEquals(healthy, chosen());
        assertEquals(healthy, chosen(), "and again -- a rejection is not a rotation slot");
    }

    /**
     * The everyday rotation, which nothing asserted.
     *
     * <p>Both existing rotation tests set {@code exhausted_at}, so they only ever exercise the
     * PRIMARY sort key. A healthy pool — nothing ever exhausted — rotates entirely on the
     * {@code last_used_at} tiebreaker, and that is the normal state of a working deployment. A
     * mutation dropping the tiebreaker killed no test.
     */
    @Test
    void aHealthyPoolRotatesRatherThanReturningTheSameMember() {
        member("a");
        member("b");

        UUID first = chosen();
        UUID second = chosen();

        assertNotEquals(first, second,
                "two never-exhausted members must alternate; without the last_used_at tiebreaker the"
                        + " pool hands out the same key every time");
        assertEquals(first, chosen(), "and comes back round rather than drifting");
    }

    /**
     * Resting an already-refused member is refused, not silently ignored.
     *
     * <p>The {@code AND rejected_at IS NULL} guard is what keeps the V52 CHECK from being violated
     * — a row cannot carry both states. A mutation removing it killed no test, and without it the
     * same call becomes a constraint violation and a bare 500.
     */
    @Test
    void anAlreadyRefusedMemberCannotBeRested() {
        UUID dead = member("dead");
        TestPoolKeys.markRejected(dead);

        assertEquals(Optional.empty(), rests.restKeepingLonger(dead),
                "reporting success here would assert a rest that the CHECK forbids and the write"
                        + " never performed");
        assertTrue(view(dead).rejectedAt() != null, "and the rejection stands");
        assertEquals(null, view(dead).rateLimitedUntil());
    }

    @Test
    void restingAnUnknownMemberReportsThatItFoundNothing() {
        assertEquals(Optional.empty(), rests.restKeepingLonger(UUID.randomUUID()));
    }

    /** Disabling is not deletion, so it must not be one-way. */
    @Test
    void aDisabledMemberCanBeBroughtBack() {
        UUID id = member("returning");
        assertTrue(pool.remove(id));
        assertInstanceOf(HarnessCredentialPool.Selection.Empty.class, AnyKeyKind.select(pool));

        assertTrue(pool.enable(id));

        assertEquals(id, chosen());
        assertFalse(pool.enable(id), "an already-enabled member reports that nothing changed");
    }

    /**
     * A mixed pool says BOTH halves, because they need different actions.
     *
     * <p>The refusal used to say only "every credential is rate limited, retry then", concealing
     * that N of the operator's keys were permanently dead. The attention row said it and the
     * dispatch refusal did not — one predicate, two surfaces, already drifted.
     */
    @Test
    void aMixedPoolReportsThePermanentlyLostHalfAsWellAsTheWait() {
        UUID resting = member("resting");
        UUID dead = member("dead");
        TestPoolKeys.markRateLimited(resting, Instant.now().plus(30, ChronoUnit.MINUTES));
        TestPoolKeys.markRejected(dead);

        HarnessCredentialPool.Selection.Resting rest = assertInstanceOf(
                HarnessCredentialPool.Selection.Resting.class, AnyKeyKind.select(pool));

        assertEquals(1, rest.rejected(),
                "the wait is only half the story; one of these keys never comes back");
    }

    /**
     * A member cannot be resting and refused at once, and the schema says so.
     *
     * <p>The pairing is what keeps the two recovery rules apart: a row claiming both has no defined
     * return time, so the selector would have to guess — and the guess that reads it as a rate limit
     * retries a dead key for ever.
     */
    @Test
    void rejectingAMemberClearsItsRateLimitRatherThanStackingBoth() {
        UUID id = member("both");
        TestPoolKeys.markRateLimited(id, Instant.now().plus(1, ChronoUnit.HOURS));

        assertTrue(keys.recordRefused(keys.stored(id).orElseThrow()));

        HarnessCredentialPool.MemberView view = pool.list().stream()
                .filter(m -> m.id().equals(id)).findFirst().orElseThrow();
        assertEquals(null, view.rateLimitedUntil(), "the V52 CHECK forbids both, so one must give way");
        assertTrue(view.rejectedAt() != null);
    }

    @Test
    void aRateLimitWithNoStatedWindowRestsForABoundedTimeRatherThanForEver() {
        // An unstated limit is still a promise that capacity returns. Leaving the member out
        // indefinitely would turn the recoverable state into the permanent one, which is the exact
        // collapse the two states exist to prevent.
        UUID id = member("unstated");

        assertTrue(rests.restKeepingLonger(id).isPresent());

        HarnessCredentialPool.Selection.Resting rest = assertInstanceOf(
                HarnessCredentialPool.Selection.Resting.class, AnyKeyKind.select(pool));
        assertTrue(rest.capacityReturnsAt().isAfter(Instant.now()));
        assertTrue(rest.capacityReturnsAt().isBefore(Instant.now().plus(2, ChronoUnit.HOURS)),
                "bounded, not indefinite");
    }

    @Test
    void aDisabledMemberIsNeverHandedOut() {
        UUID id = member("disabled");
        assertTrue(pool.remove(id));

        assertInstanceOf(HarnessCredentialPool.Selection.Empty.class, AnyKeyKind.select(pool));
    }

    /**
     * A key that cannot be decrypted retires itself.
     *
     * <p>{@code EncryptionService} throws {@code IllegalStateException}, not {@code SQLException},
     * so this used to escape the selector as a bare 500 — with {@code last_used_at} already
     * committed, the member still in the pool, and nothing naming which one. It came round again
     * every rotation: a permanently intermittent failure with no diagnostic. Reachable whenever the
     * keyset rotates or a row is restored from a backup taken under a different one.
     */
    @Test
    void aMemberWhoseKeyCannotBeDecryptedLeavesThePoolInsteadOfFailingForever() {
        UUID broken = member("broken");
        UUID healthy = member("healthy");
        // Ciphertext that is not ours: the AAD binding cannot verify, so decryption fails the way a
        // rotated keyset would.
        sql("UPDATE harness_credential SET api_key = 'not-a-tink-ciphertext' WHERE id = '"
                + broken + "'");
        sql("UPDATE harness_credential SET exhausted_at = now() WHERE id = '" + healthy + "'");

        // The broken one sorts first, so it is what select() reaches.
        assertEquals(healthy, chosen(), "the same call is paid by the healthy member");

        assertTrue(view(broken).rejectedAt() != null,
                "it must leave the pool; leaving it in makes one dispatch in N fail for ever");
    }

    /** The retry ends when every key is unreadable, and a key asked for by its id is never replaced by another. */
    @Test
    void unreadableKeysAloneRefuseTheCall() {
        UUID first = member("unreadable-1");
        UUID second = member("unreadable-2");
        UUID asked = member("unreadable-3");
        sql("UPDATE harness_credential SET api_key = 'not-a-tink-ciphertext' WHERE id IN ('" + first + "', '"
                + second + "', '" + asked + "')");

        assertEquals(Optional.empty(), pool.reselect(providerOf(asked), asked));
        assertNull(view(first).rejectedAt(), "the pick of one key reads no other");
        assertEquals(new HarnessCredentialPool.Selection.AllRejected(3), AnyKeyKind.select(pool));
    }

    @Test
    void theKeyIsEncryptedAtRestAndComesBackDecrypted() {
        // A raw read must not yield the key: every registry in this codebase stores it Tink-encrypted
        // with the AAD bound to its own row, and a selection that returned ciphertext would hand the
        // agent something that cannot call a model.
        UUID id = member("crypto");

        assertEquals("TEST-agent-key-crypto", assertInstanceOf(
                HarnessCredentialPool.Selection.Chosen.class, AnyKeyKind.select(pool)).member().apiKey());
        assertFalse(column(id, "api_key").contains("TEST-agent-key-crypto"),
                "the stored form is ciphertext, not the key");
    }

    /** Switching a provider off takes its keys from runs and reviews alike; no key of it needs to change. */
    @Test
    void aSwitchedOffProvidersKeyIsNeverHandedOut() {
        UUID provider = provider("https://api.openai.com/v1");
        UUID key = TestPoolKeys.addTo(provider, "TEST-pool-off-" + UUID.randomUUID(), "TEST-agent-key");
        assertEquals(key, chosen(), "switched on, the provider's key serves");

        sql("UPDATE llm_provider SET enabled = FALSE WHERE id = '" + provider + "'");

        assertInstanceOf(HarnessCredentialPool.Selection.Empty.class, AnyKeyKind.select(pool));
        assertInstanceOf(HarnessCredentialPool.Selection.Empty.class, pool.selectForProvider(provider));
        assertEquals(Optional.empty(), pool.reselect(provider, key));
    }

    /**
     * A harness calls its vendor's own host whatever the provider's URL says. A gateway's key sent there is refused,
     * and would then be marked refused for the reviews it pays.
     */
    @Test
    void aGatewaysKeyPaysReviewsAndNeverAHarnessRun() {
        UUID provider = provider(GATEWAY);
        UUID key = TestPoolKeys.addTo(provider, "TEST-pool-gateway-" + UUID.randomUUID(), "TEST-agent-key");

        assertInstanceOf(HarnessCredentialPool.Selection.Empty.class, pool.select(Optional.of("openai")));
        assertInstanceOf(HarnessCredentialPool.Selection.Empty.class, AnyKeyKind.select(pool));
        HarnessCredentialPool.PoolMember member = assertInstanceOf(HarnessCredentialPool.Selection.Chosen.class,
                pool.selectForProvider(provider)).member();
        assertEquals(key, member.id());
        assertEquals("TEST-agent-key", member.apiKey());
    }

    /** The vendor's host alone and a trailing slash are the vendor's own API too. */
    @Test
    void theVendorsHostAloneIsItsOwnApi() {
        UUID provider = provider("https://api.openai.com/");
        UUID key = TestPoolKeys.addTo(provider, "TEST-pool-host-" + UUID.randomUUID(), "TEST-agent-key");

        assertEquals(key, chosen());
    }

    /** The provider holds the URL, so an edit of it reaches every key it has, in a pick and on the screen. */
    @Test
    void aKeysBaseUrlIsItsProvidersAlsoAfterAnEdit() {
        UUID provider = provider(GATEWAY);
        UUID key = TestPoolKeys.addTo(provider, "TEST-pool-url-" + UUID.randomUUID(), "TEST-agent-key");
        String edited = "https://TEST-edited.example.test/v1";
        sql("UPDATE llm_provider SET base_url = '" + edited + "' WHERE id = '" + provider + "'");

        assertEquals(edited, assertInstanceOf(HarnessCredentialPool.Selection.Chosen.class,
                pool.selectForProvider(provider)).member().baseUrl());
        assertEquals(edited, view(key).baseUrl());
    }

    @Test
    void aProvidersPickRotatesOverItsOwnKeysOnly() {
        UUID provider = provider(GATEWAY);
        UUID first = TestPoolKeys.addTo(provider, "TEST-pool-own-1-" + UUID.randomUUID(), "TEST-agent-key");
        UUID second = TestPoolKeys.addTo(provider, "TEST-pool-own-2-" + UUID.randomUUID(), "TEST-agent-key");
        TestPoolKeys.addTo(provider(GATEWAY), "TEST-pool-others-" + UUID.randomUUID(), "TEST-agent-key");

        Set<UUID> picked = new HashSet<>();
        for (int pick = 0; pick < 2; pick++) {
            picked.add(assertInstanceOf(HarnessCredentialPool.Selection.Chosen.class,
                    pool.selectForProvider(provider)).member().id());
        }

        assertEquals(Set.of(first, second), picked);
    }

    /** Why a provider has no key counts that provider's keys: another provider's resting key is no reason to wait. */
    @Test
    void aProviderWithNoUsableKeySaysWhy() {
        UUID provider = provider(GATEWAY);
        UUID key = TestPoolKeys.addTo(provider, "TEST-pool-why-" + UUID.randomUUID(), "TEST-agent-key");
        UUID other = TestPoolKeys.addTo(provider(GATEWAY), "TEST-pool-rest-" + UUID.randomUUID(), "TEST-agent-key");
        TestPoolKeys.markRateLimited(other, Instant.now().plus(1, ChronoUnit.HOURS));

        TestPoolKeys.markRejected(key);

        assertEquals(new HarnessCredentialPool.Selection.AllRejected(1), pool.selectForProvider(provider));
    }

    @Test
    void oneKeyIsPickedAgainOnlyWhileItCanPay() {
        UUID key = member("again");
        member("another");
        UUID provider = providerOf(key);

        assertEquals(Optional.of(key), pool.reselect(provider, key).map(HarnessCredentialPool.PoolMember::id));

        TestPoolKeys.markRejected(key);
        assertEquals(Optional.empty(), pool.reselect(provider, key), "a refused key is not replaced by another one");
        pool.clearRejection(key);
        assertEquals(Optional.of(key), pool.reselect(provider, key).map(HarnessCredentialPool.PoolMember::id));
        pool.remove(key);
        assertEquals(Optional.empty(), pool.reselect(provider, key));
        assertEquals(Optional.empty(), pool.reselect(provider, UUID.randomUUID()));
    }

    /** The caller sends the key to its provider's URL, so a usable key of another provider is no answer. */
    @Test
    void aKeyIsNotPickedAgainForAnotherProvider() {
        UUID key = member("elsewhere");

        assertEquals(Optional.empty(), pool.reselect(provider(GATEWAY), key));
    }

    private UUID providerOf(UUID key) {
        return UUID.fromString(column(key, "provider_id"));
    }

    private static final String GATEWAY = "https://TEST-gateway.example.test/v1";

    /** A provider of this test's own, with no key. The keys left on it are switched off after each test. */
    private UUID provider(String baseUrl) {
        UUID id = UUID.randomUUID();
        sql("INSERT INTO llm_provider (id, name, type, base_url, enabled, is_default) VALUES ('" + id
                + "', 'TEST-pool-own-provider', 'openai', '" + baseUrl + "', TRUE, FALSE)");
        return id;
    }

    private String column(UUID id, String name) {
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement();
             var rs = s.executeQuery("SELECT " + name + " FROM harness_credential WHERE id = '" + id + "'")) {
            return rs.next() ? rs.getString(1) : "";
        } catch (SQLException e) {
            throw new IllegalStateException("read failed", e);
        }
    }

    private void sql(String statement) {
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.executeUpdate(statement);
        } catch (SQLException e) {
            throw new IllegalStateException("setup failed: " + statement, e);
        }
    }
}
