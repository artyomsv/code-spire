package dev.codespire.orchestrator.factory;

import dev.codespire.contract.review.TokenType;
import dev.codespire.orchestrator.caps.CapRefusal;
import dev.codespire.orchestrator.caps.SpendGate;
import dev.codespire.orchestrator.llm.LlmModelPricer;
import dev.codespire.orchestrator.llm.LlmModelRegistry;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Who pays for the fix of a {@code FixRunDispatcher} unit test: the real {@link RunFunding} over fakes that open no database. */
abstract class FixRunFundingFixture {

    static final UUID CREDENTIAL_ID = UUID.fromString("00000000-0000-0000-0000-0000000000aa");
    static final int SECRET_VERSION = 7;

    SpendGate.Decision cap = SpendGate.Decision.of(CapRefusal.allow());
    HarnessCredentialPool.Selection selection =
            new HarnessCredentialPool.Selection.Chosen(pooledKey());
    boolean priceable = true;

    /** The seat a fix paid with a subscription gets; empty when every seat rests until {@link #SEAT_BACK}. */
    Optional<HarnessCredentialPool.PoolMember> seat = Optional.empty();
    static final Instant SEAT_BACK = Instant.parse("2027-01-01T00:00:00Z");

    /** What the run worker last read for the harness; null means nothing was, so the tag is used. */
    String pinned;

    /** The agent images with a toolchain that the deployment lists for the harness. */
    final Map<String, String> listed = Map.of("test-java", "TEST-java-image");

    // --- what the fakes recorded -----------------------------------------------------------

    final List<String> order = new ArrayList<>();
    final List<Optional<String>> keyKindsAsked = new ArrayList<>();
    final List<String> capsAsked = new ArrayList<>();

    /** The real funding rules over fakes, so a fix is refused and paid as a build is. */
    RunFunding funding() {
        RunFunding funding = new RunFunding();
        funding.pool = new HarnessCredentialPool() {
            // Both picks overridden; left to the real ones they would open a database.
            @Override
            public Selection select(Optional<String> keyKind) {
                order.add("credential");
                keyKindsAsked.add(keyKind);
                return selection;
            }

            @Override
            public Optional<PoolMember> selectSubscription(String harness) {
                order.add("seat");
                return seat;
            }
        };
        funding.seatRests = new SeatRestStore() {
            @Override
            public PoolHealth seatHealth(String harness) {
                return new PoolHealth(1, 0, 1, SEAT_BACK, 0, null, 0);
            }
        };
        funding.catalogues = new HarnessCatalogues() {
            // The real one reads the database; this plain unit test answers what the worker last read.
            @Override
            public Admission admit(String harness, String model, String effort) {
                return new Admission("TEST-refused".equals(effort) ? "effort_not_offered" : null,
                        pinned != null ? pinned : "spire-agent-codex:1");
            }

            @Override
            public Admission admit(HarnessImage image, String model, String effort) {
                if (image.toolchain() == null) return admit(image.harness(), model, effort);
                return listed.containsKey(image.toolchain()) ? new Admission(null, listed.get(image.toolchain()))
                        : new Admission(ToolchainImages.UNCONFIGURED, null);
            }
        };
        funding.pricer = new LlmModelPricer() {
            @Override
            public List<TokenType> unpricedTypes(String model, String harness) {
                return priceable ? List.of() : List.of(TokenType.OUTPUT);
            }
        };
        funding.models = new LlmModelRegistry() {
            @Override public boolean isDisabled(String model) { return false; }
        };
        funding.spend = new SpendGate() {
            @Override
            public Decision decide() {
                capsAsked.add("cap");
                return cap;
            }
        };
        return funding;
    }

    /** A signed-in seat whose stored file holds a refresh token, which no agent may get. */
    static HarnessCredentialPool.PoolMember signedInSeat() {
        return new HarnessCredentialPool.PoolMember(CREDENTIAL_ID, "TEST-seat", "codex", "https://example.invalid",
                "{\"tokens\":{\"access_token\":\"TEST-access\",\"refresh_token\":\"TEST-refresh\",\"account_id\":\"TEST-account\"}}",
                SECRET_VERSION);
    }

    private static HarnessCredentialPool.PoolMember pooledKey() {
        return new HarnessCredentialPool.PoolMember(CREDENTIAL_ID, "pool-1", "openai", "https://example.invalid",
                "TEST-harness-key-do-not-print", SECRET_VERSION);
    }

    void resetFunding() {
        cap = SpendGate.Decision.of(CapRefusal.allow());
        selection = new HarnessCredentialPool.Selection.Chosen(pooledKey());
        priceable = true;
        seat = Optional.empty();
        order.clear();
        keyKindsAsked.clear();
        capsAsked.clear();
    }
}
