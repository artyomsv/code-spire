package dev.codespire.orchestrator.llm;

import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.llm.LlmCredential;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.factory.ProviderKeys;
import dev.codespire.orchestrator.factory.ProviderKeys.KeyInput;
import dev.codespire.orchestrator.factory.SeatSentences;
import dev.codespire.orchestrator.factory.TestPoolKeys;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which key of the provider pays a review: one for each round, and none of another provider. */
@QuarkusTest
class WorkerLlmKeysTest extends WorkerLlmFixture {

    private static final String GATEWAY = "https://TEST-gateway.example.invalid/v1";

    @Inject ReviewKeyUse keyUse;
    @Inject ProviderKeys keys;

    private final Map<String, UUID> keyIds = new HashMap<>();

    /** The key that pays is one of the named provider's own, and the call goes to that provider's URL. */
    @Test
    void aReviewSpendsAKeyOfItsOwnProvider() throws Exception {
        UUID named = provider("TEST-named", "openai", true);
        TestPoolKeys.eraseOf(dataSource, named);
        TestPoolKeys.addTo(named, "TEST-own-" + UUID.randomUUID(), "TEST-own-key");

        DefaultLlm llm = credentials.resolveForReview(reviewOn(repository(named, namedModel)), ROUND);

        LlmCredential packed = mapper.readValue(
                encryption.decryptString(llm.packed(), LlmCredential.aad(workspace)), LlmCredential.class);
        assertEquals("TEST-own-key", packed.apiKey());
        assertEquals("https://llm.example.invalid", packed.baseUrl());
        assertEquals(keyUse.keyOf(ReviewIds.reviewId(new RepoRef(workspace, "TEST-repo"), 1), ROUND).orElseThrow(),
                llm.keyId(), "it names the key it carries");
        assertEquals(llm.keyId().toString(), packed.keyId(), "and tells the worker, which names it as the payer");
        assertEquals("TEST-named", llm.providerName());
    }

    /** Another provider's key never pays: the payer would change without the operator choosing it. */
    @Test
    void aProviderWithNoUsableKeyRefuses() throws Exception {
        UUID named = provider("TEST-keyless", "openai", true);
        TestPoolKeys.eraseOf(dataSource, named);
        String reviewId = reviewOn(repository(named, namedModel));

        DefaultLlm llm = credentials.resolveForReview(reviewId, ROUND);

        assertEquals(DefaultLlm.Refusal.NO_USABLE_KEY, llm.refusal());
        assertTrue(llm.isKeyRefusal());
        assertTrue(llm.detail().startsWith("provider_key_unavailable"), llm.detail());
        assertTrue(llm.note().contains("TEST-keyless"), llm.note());
    }

    @Test
    void theDefaultProviderWithNoUsableKeyRefuses() throws Exception {
        TestPoolKeys.eraseOf(dataSource, createdProviders.getFirst());

        DefaultLlm llm = credentials.resolveForReview(reviewOn(repository(null, null)), ROUND);

        assertEquals(DefaultLlm.Refusal.NO_USABLE_KEY, llm.refusal());
        assertTrue(llm.note().contains("TEST-default-"), "the note names the default provider: " + llm.note());
    }

    /** The default provider has a key that can pay, and it does not: only a raised budget or the reset changes that. */
    @Test
    void aProviderWhoseKeysReachedTheirBudgetRefusesWithTheDate() throws Exception {
        UUID named = providerWithKeys("TEST-key-spent");
        String reviewId = reviewOn(repository(named, namedModel));
        assertEquals("TEST-key-spent", keyPackedFor(reviewId, ROUND));
        TestPoolKeys.spendBudget(dataSource, idOf("TEST-key-spent"));

        DefaultLlm llm = credentials.resolveForReview(reviewId, ROUND);

        String until = SeatSentences.utc(TestPoolKeys.resetOf(named, idOf("TEST-key-spent")));
        assertEquals(DefaultLlm.Refusal.KEY_BUDGET_REACHED, llm.refusal());
        assertTrue(llm.isKeyRefusal());
        assertTrue(llm.detail().startsWith("key_budget_reached") && llm.detail().contains(until), llm.detail());
        assertTrue(llm.note().contains("TEST-rotating") && llm.note().contains(until), llm.note());
    }

    /** Two keys in rotation: without the round's record the second call would be paid with the other one. */
    @Test
    void everyCallOfARoundIsPaidWithOneKey() throws Exception {
        String reviewId = reviewOn(repository(providerWithKeys("TEST-key-a", "TEST-key-b"), namedModel));

        String first = keyPackedFor(reviewId, ROUND);

        assertEquals(first, keyPackedFor(reviewId, ROUND));
        assertEquals(first, keyPackedFor(reviewId, ROUND));
        assertEquals(idOf(first), keyUse.keyOf(reviewId, ROUND).orElseThrow(), "the record names the key that pays");
    }

    @Test
    void aNewRoundTakesTheNextKey() throws Exception {
        String reviewId = reviewOn(repository(providerWithKeys("TEST-key-a", "TEST-key-b"), namedModel));

        String first = keyPackedFor(reviewId, ROUND);
        String second = keyPackedFor(reviewId, ROUND + "#run2");

        assertNotEquals(first, second);
        assertEquals(first, keyPackedFor(reviewId, ROUND), "the first round keeps its own");
    }

    @Test
    void aRoundWhoseKeyWasRefusedGoesOnWithAnotherOne() throws Exception {
        String reviewId = reviewOn(repository(providerWithKeys("TEST-key-a", "TEST-key-b"), namedModel));
        String first = keyPackedFor(reviewId, ROUND);
        TestPoolKeys.markRejected(idOf(first));

        String second = keyPackedFor(reviewId, ROUND);

        assertNotEquals(first, second);
        assertEquals(idOf(second), keyUse.keyOf(reviewId, ROUND).orElseThrow(), "the round's later charges name it");
        assertEquals(second, keyPackedFor(reviewId, ROUND));
    }

    @Test
    void aRoundWhoseOnlyKeyWasRefusedIsRefused() throws Exception {
        String reviewId = reviewOn(repository(providerWithKeys("TEST-key-only"), namedModel));
        TestPoolKeys.markRejected(idOf(keyPackedFor(reviewId, ROUND)));

        assertEquals(DefaultLlm.Refusal.NO_USABLE_KEY, credentials.resolveForReview(reviewId, ROUND).refusal());
    }

    /** The recorded key still works, but it is the old provider's: at the new provider's URL it would be given away. */
    @Test
    void aRoundMovedToAnotherProviderLeavesTheOldProvidersKeyBehind() throws Exception {
        UUID repository = repository(providerWithKeys("TEST-key-old"), namedModel);
        String reviewId = reviewOn(repository);
        assertEquals("TEST-key-old", keyPackedFor(reviewId, ROUND));
        execute("UPDATE repository SET review_llm_provider_id=? WHERE id=?", providerWithKeys("TEST-key-new"), repository);

        assertEquals("TEST-key-new", keyPackedFor(reviewId, ROUND));
        assertEquals(idOf("TEST-key-new"), keyUse.keyOf(reviewId, ROUND).orElseThrow());
    }

    /**
     * An operator moves an OpenAI provider with two live keys to a compatible third-party gateway and replaces the first
     * key. No review selects the second, which is still a vendor key.
     */
    @Test
    void aKeyThatWasNotReplacedDoesNotFollowItsProviderToAGateway() throws Exception {
        UUID named = providerWithKeys("TEST-vendor-1", "TEST-vendor-2");
        String reviewId = reviewOn(repository(named, namedModel));
        TestPoolKeys.moveTo(named, GATEWAY);
        keys.update(TestPoolKeys.at(named), idOf("TEST-vendor-1"),
                new KeyInput("TEST-replaced-" + UUID.randomUUID(), "TEST-gateway-key", null, null));

        for (int run = 1; run <= 3; run++) {
            assertEquals("TEST-gateway-key", keyPackedFor(reviewId, ROUND + "#run" + run));
        }
    }

    /** The round began at the vendor, and its key is not sent to the gateway for the calls that are left. */
    @Test
    void aRoundsOwnKeyWaitsWhenItsProviderMoves() throws Exception {
        UUID named = providerWithKeys("TEST-vendor-1");
        String reviewId = reviewOn(repository(named, namedModel));
        assertEquals("TEST-vendor-1", keyPackedFor(reviewId, ROUND));
        TestPoolKeys.moveTo(named, GATEWAY);

        DefaultLlm llm = credentials.resolveForReview(reviewId, ROUND);

        assertEquals(DefaultLlm.Refusal.KEY_ADDRESS_CHANGED, llm.refusal());
        assertTrue(llm.isKeyRefusal());
        assertTrue(llm.detail().startsWith("key_address_changed"), llm.detail());
        assertTrue(llm.note().contains("TEST-rotating") && llm.note().contains("Press Check"), llm.note());

        TestPoolKeys.moveTo(named, "https://llm.example.invalid/");
        assertEquals("TEST-vendor-1", keyPackedFor(reviewId, ROUND), "moved back, it pays again");
    }

    /** Priceability comes first: a pick for a call that is then refused would take another review's turn. */
    @Test
    void anUnpriceableModelTakesNoPlaceInTheRotation() throws Exception {
        UUID named = providerWithKeys("TEST-key-unspent");
        String reviewId = reviewOn(repository(named, "TEST-uncatalogued-" + UUID.randomUUID()));

        assertEquals(DefaultLlm.Refusal.MODEL_NOT_PRICEABLE, credentials.resolveForReview(reviewId, ROUND).refusal());

        assertEquals(0L, count("SELECT count(*) FROM harness_credential WHERE provider_id=?"
                + " AND last_used_at IS NOT NULL", named));
        assertEquals(Optional.empty(), keyUse.keyOf(reviewId, ROUND));
    }

    private String keyPackedFor(String reviewId, String slot) throws Exception {
        DefaultLlm llm = credentials.resolveForReview(reviewId, slot);
        assertTrue(llm.isSpendable(), llm.detail());
        return mapper.readValue(encryption.decryptString(llm.packed(), LlmCredential.aad(workspace)), LlmCredential.class)
                .apiKey();
    }

    /** An enabled provider whose only keys have these secrets. */
    private UUID providerWithKeys(String... secrets) throws Exception {
        UUID id = provider("TEST-rotating", "openai", true);
        TestPoolKeys.eraseOf(dataSource, id);
        for (String secret : secrets) {
            keyIds.put(secret, TestPoolKeys.addTo(id, "TEST-round-" + UUID.randomUUID(), secret));
        }
        return id;
    }

    private UUID idOf(String secret) {
        return keyIds.get(secret);
    }

    private long count(String sql, Object parameter) throws Exception {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setObject(1, parameter);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }
}
