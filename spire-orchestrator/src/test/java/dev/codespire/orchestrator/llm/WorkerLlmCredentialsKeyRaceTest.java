package dev.codespire.orchestrator.llm;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.llm.ModelParamProfile;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.factory.HarnessCredentialPool;
import dev.codespire.orchestrator.settings.AppSettingRepository;
import dev.codespire.orchestrator.settings.ReviewDiffLimitFixture;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Two calls of one round that pick a key at the same moment: the second finds the first one's key recorded and is paid
 * with it, so both charges name the key that paid. Every collaborator is a fake: no container, no database.
 */
class WorkerLlmCredentialsKeyRaceTest {

    private static final WorkerLlmCredentials.Round ROUND =
            new WorkerLlmCredentials.Round("review::TEST-ws/TEST-repo#1", "TEST-commit");
    private static final UUID PROVIDER = UUID.fromString("00000000-0000-4000-8000-0000000000a0");
    private static final UUID WINNER = UUID.fromString("00000000-0000-4000-8000-0000000000a1");
    private static final UUID PICKED = UUID.fromString("00000000-0000-4000-8000-0000000000a2");

    private final ObjectMapper mapper = new ObjectMapper();
    private final List<String> encrypted = new ArrayList<>();
    private final List<UUID> records = new ArrayList<>();
    private boolean winnerCanPay = true;

    @Test
    void theCallThatRecordsSecondIsPaidWithTheFirstOnesKey() throws Exception {
        assertEquals("TEST-key-" + WINNER, packedKey());
        assertEquals(List.of(PICKED), records, "this call's own record, which the winner's outlived");
    }

    /** The winner died in the same moment: the call goes on with the key it picked rather than fail. */
    @Test
    void aWinnerThatCanNoLongerPayLeavesThePickedKey() throws Exception {
        winnerCanPay = false;

        assertEquals("TEST-key-" + PICKED, packedKey());
        assertEquals(List.of(PICKED, PICKED), records, "recorded again, so the charge does not name the dead key");
    }

    private String packedKey() throws Exception {
        DefaultLlm llm = credentials().resolveDefault(ROUND);
        assertTrue(llm.isSpendable(), llm.detail());
        return mapper.readTree(encrypted.getFirst()).path("apiKey").asText();
    }

    /** Empty at the first read; then the other call's record, which this call's own does not replace. */
    private ReviewKeyUse recordedMeanwhile() {
        return new ReviewKeyUse() {
            private boolean recorded;

            @Override
            public Optional<UUID> keyOf(String reviewId, String slot) {
                return recorded ? Optional.of(WINNER) : Optional.empty();
            }

            @Override
            public void record(String reviewId, String slot, UUID keyId) {
                recorded = true;
                records.add(keyId);
            }
        };
    }

    private HarnessCredentialPool pool() {
        return new HarnessCredentialPool() {
            @Override
            public Selection selectForProvider(UUID providerId) {
                return new Selection.Chosen(member(PICKED));
            }

            @Override
            public Optional<PoolMember> reselect(UUID providerId, UUID keyId) {
                return winnerCanPay && PROVIDER.equals(providerId) ? Optional.of(member(keyId)) : Optional.empty();
            }
        };
    }

    private static HarnessCredentialPool.PoolMember member(UUID id) {
        return new HarnessCredentialPool.PoolMember(id, "TEST-label", "openai", "https://llm.example.invalid",
                "TEST-key-" + id);
    }

    private WorkerLlmCredentials credentials() {
        WorkerLlmCredentials credentials = new WorkerLlmCredentials();
        credentials.registry = new LlmProviderRegistry() {
            @Override
            public Optional<ResolvedDefault> resolveDefaultWithModel() {
                return Optional.of(new ResolvedDefault(new LlmProviderConfig(PROVIDER, "TEST-provider", "openai",
                        "https://llm.example.invalid", 0.2, null, true, true), "TEST-model"));
            }
        };
        credentials.models = new LlmModelRegistry() {
            @Override
            public boolean isPriceable(String model) {
                return true;
            }

            @Override
            public Optional<ModelParamProfile> profileForName(String name) {
                return Optional.of(ModelParamProfile.legacyDefault());
            }
        };
        credentials.encryption = new EncryptionService(EncryptionService.generateKeysetBase64()) {
            @Override
            public String encryptString(String plaintext, String aad) {
                encrypted.add(plaintext);
                return "TEST-ciphertext";
            }
        };
        credentials.mapper = mapper;
        credentials.inputLimits = noLimits();
        credentials.pool = pool();
        credentials.keyUse = recordedMeanwhile();
        return credentials;
    }

    private static ReviewInputLimits noLimits() {
        ReviewInputLimits limits = new ReviewInputLimits() {
            @Override
            Optional<Long> contextWindow(String model) {
                return Optional.empty();
            }
        };
        limits.diffLimit = ReviewDiffLimitFixture.over(new AppSettingRepository() {
            @Override
            public Optional<String> getStrictly(String key) {
                return Optional.empty();
            }
        });
        return limits;
    }
}
