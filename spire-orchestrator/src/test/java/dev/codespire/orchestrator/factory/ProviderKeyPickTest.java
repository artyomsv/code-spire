package dev.codespire.orchestrator.factory;

import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Which key of a provider pays: only its own, and only while the provider is on. A harness run is paid only with a key
 * for the vendor's own API.
 */
@QuarkusTest
class ProviderKeyPickTest extends HarnessPoolFixture {

    private static final String GATEWAY = "https://TEST-gateway.example.test/v1";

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

    /** The screen shows the provider's address. The key was accepted at the old one, so no pick takes it to the new one. */
    @Test
    void aKeyDoesNotFollowItsProviderToANewAddress() {
        UUID provider = provider(GATEWAY);
        UUID key = TestPoolKeys.addTo(provider, "TEST-pool-url-" + UUID.randomUUID(), "TEST-agent-key");
        String edited = "https://TEST-edited.example.test/v1";
        TestPoolKeys.moveTo(provider, edited);

        assertEquals(new HarnessCredentialPool.Selection.AddressChanged(1), pool.selectForProvider(provider));
        assertEquals(Optional.empty(), pool.reselect(provider, key), "a round's own key waits too");
        assertEquals(edited, view(key).baseUrl());
    }

    /** One API with and without the slash. */
    @Test
    void aTrailingSlashIsNoNewAddress() {
        UUID provider = provider(GATEWAY);
        UUID key = TestPoolKeys.addTo(provider, "TEST-pool-slash-" + UUID.randomUUID(), "TEST-agent-key");
        TestPoolKeys.moveTo(provider, GATEWAY + "/");

        assertEquals(Optional.of(key), pool.reselect(provider, key).map(HarnessCredentialPool.PoolMember::id));
    }

    /** A harness calls the vendor's own host, and this key was accepted at a gateway only. */
    @Test
    void aGatewaysKeyWaitsWhenItsProviderMovesToTheVendor() {
        UUID provider = provider(GATEWAY);
        TestPoolKeys.addTo(provider, "TEST-pool-to-vendor-" + UUID.randomUUID(), "TEST-agent-key");
        TestPoolKeys.moveTo(provider, "https://api.openai.com/v1");

        assertEquals(new HarnessCredentialPool.Selection.AddressChanged(1), pool.select(Optional.of("openai")));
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

    /** A provider of this test's own, with no key. The keys left on it are switched off after each test. */
    private UUID provider(String baseUrl) {
        UUID id = UUID.randomUUID();
        sql("INSERT INTO llm_provider (id, name, type, base_url, enabled, is_default) VALUES ('" + id
                + "', 'TEST-pool-own-provider', 'openai', '" + baseUrl + "', TRUE, FALSE)");
        return id;
    }
}
