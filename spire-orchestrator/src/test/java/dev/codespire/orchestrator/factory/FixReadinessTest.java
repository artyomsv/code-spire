package dev.codespire.orchestrator.factory;

import dev.codespire.contract.review.TokenType;
import dev.codespire.contract.work.PayWith;
import dev.codespire.orchestrator.TestRepositoryProjection;
import dev.codespire.orchestrator.caps.SpendGate;
import dev.codespire.orchestrator.llm.LlmModelPricer;
import dev.codespire.orchestrator.llm.LlmModelRegistry;
import dev.codespire.orchestrator.provider.ProviderRole;
import dev.codespire.orchestrator.provider.ProviderView;
import dev.codespire.orchestrator.repository.RepositoryAccounts;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What stops a {@code /fix} before anybody types one, and what does not count because it passes by itself. A plain unit
 * test: every pick fails it, because a screen must not use up a key's turn.
 */
class FixReadinessTest {

    private static final Instant LATER = Instant.parse("2027-01-01T00:00:00Z");
    private static final PoolHealth USABLE = new PoolHealth(1, 0, 0, null, 0, null, 0);

    private BuildDefaults.Defaults setup = setup(PayWith.API_KEY);
    private Optional<ProviderView> account = Optional.of(account(true, "TEST-bot"));
    private boolean modelOff;
    private List<TokenType> unpriced = List.of();
    private String catalogueRefusal;
    private PoolHealth keys = USABLE;
    private boolean seat;
    private boolean poolUnreadable;

    private static BuildDefaults.Defaults setup(String payWith) {
        return FixRunDispatcherFixture.buildSetup("codex", "high", payWith);
    }

    private static ProviderView account(boolean enabled, String login) {
        return new ProviderView("TEST-account", "TEST-factory", "github", "https://forge.example.test", "bearer", null, true,
                "900001", enabled, List.of(), null, login, null, null, null, null, "FACTORY", null, null, List.of(), List.of());
    }

    private Optional<String> problem() {
        FixReadiness readiness = new FixReadiness();
        readiness.config = new FactoryConfig() {
            @Override public Map<String, String> agentImage() { return Map.of("codex", "TEST-image"); }
            @Override public long wallClockSeconds() { return 1; }
            @Override public long reviewWallClockSeconds() { return 1; }
            @Override public long reviewWallClockMaxSeconds() { return 1; }
            @Override public Fix fix() { throw new AssertionError("a fix runs on the build setup"); }
        };
        readiness.builds = new BuildDefaults() {
            @Override public Defaults get(UUID repository) { return setup; }
        };
        readiness.accounts = new RepositoryAccounts() {
            @Override public Optional<ProviderView> registration(UUID repository, ProviderRole role) {
                assertEquals(ProviderRole.FACTORY, role);
                return account;
            }
        };
        readiness.pool = pool();
        readiness.funding = funding();
        return readiness.problem(TestRepositoryProjection.REPOSITORY_ID);
    }

    private HarnessCredentialPool pool() {
        return new HarnessCredentialPool() {
            @Override public PoolHealth keyHealth(Optional<String> kind) {
                if (poolUnreadable) throw new IllegalStateException("The harness credential pool could not be read");
                assertEquals(Optional.of("openai"), kind);
                return keys;
            }
            @Override public boolean hasSubscription(String harness) { return seat; }
            @Override public Selection select(Optional<String> kind) { throw new AssertionError("a pick is a write"); }
            @Override public Optional<PoolMember> selectSubscription(String harness) { throw new AssertionError("a pick is a write"); }
        };
    }

    private RunFunding funding() {
        RunFunding funding = new RunFunding();
        funding.models = new LlmModelRegistry() {
            @Override public boolean isDisabled(String model) { return modelOff; }
        };
        funding.catalogues = new HarnessCatalogues() {
            @Override public Admission admit(String harness, String model, String effort) {
                return new Admission(catalogueRefusal, "TEST-image");
            }
        };
        funding.pricer = new LlmModelPricer() {
            @Override public List<TokenType> unpricedTypes(String model, String harness) { return unpriced; }
        };
        funding.spend = new SpendGate() {
            @Override public Decision decide() { throw new AssertionError("a cap passes by itself and has its own row"); }
        };
        return funding;
    }

    private void assertProblem(String part) {
        String said = problem().orElseThrow(() -> new AssertionError("expected: " + part));
        assertTrue(said.contains(part), said);
    }

    @Test
    void aCompleteRepositoryHasNoProblem() {
        assertEquals(Optional.empty(), problem());
        setup = setup(PayWith.SUBSCRIPTION);
        seat = true;
        assertEquals(Optional.empty(), problem());
    }

    @Test
    void noBuildSetupIsSaidFirst() {
        setup = BuildDefaults.Defaults.none();
        account = Optional.empty();
        assertEquals(Optional.of(FixSentences.NO_BUILD_SETUP), problem());
    }

    @Test
    void anAccountThatCannotPushIsAProblem() {
        for (Optional<ProviderView> unusable : List.of(Optional.<ProviderView>empty(),
                Optional.of(account(false, "TEST-bot")), Optional.of(account(true, " ")))) {
            account = unusable;
            assertEquals(Optional.of(FixSentences.NO_ACCOUNT), problem(), unusable.toString());
        }
    }

    @Test
    void whatTheModelCannotDoIsAProblem() {
        modelOff = true;
        assertProblem("is switched off in the catalogue");
        modelOff = false;
        unpriced = List.of(TokenType.OUTPUT, TokenType.REASONING);
        assertProblem("has no price for OUTPUT, REASONING");
        unpriced = List.of();
        for (String refusal : List.of("model_not_run_by_harness", "effort_not_offered", "effort_unverifiable")) {
            catalogueRefusal = refusal;
            assertTrue(problem().orElseThrow().endsWith("."), refusal + " has a sentence");
        }
    }

    /** A seat has no price list, and no key helps it. */
    @Test
    void aSeatIsAskedForASeatOnly() {
        setup = setup(PayWith.SUBSCRIPTION);
        unpriced = List.of(TokenType.OUTPUT);
        modelOff = true;
        assertProblem("No API key is used in its place");
        seat = true;
        keys = new PoolHealth(0, 0, 0, null, 0, null, 0);
        assertEquals(Optional.empty(), problem());
    }

    @Test
    void keysThatAPersonMustRepairAreAProblem() {
        keys = new PoolHealth(0, 0, 0, null, 0, null, 0);
        assertProblem("No usable `openai` API key is configured");
        keys = new PoolHealth(2, 2, 0, null, 0, null, 0);
        assertProblem("refused by its provider");
        keys = new PoolHealth(1, 0, 0, null, 0, null, 1);
        assertProblem("Press Check on the key");
    }

    /** The row would come and go with the vendor's limits, and each of these has a row of its own. */
    @Test
    void whatPassesByItselfIsNoProblem() {
        keys = new PoolHealth(1, 0, 1, LATER, 0, null, 0);
        assertEquals(Optional.empty(), problem());
        keys = new PoolHealth(1, 0, 0, null, 1, LATER, 0);
        assertEquals(Optional.empty(), problem());
    }

    /** A failed read is thrown, so that no reader shows it as a rule. */
    @Test
    void anUnreadablePoolIsNoProblemOfTheRepository() {
        poolUnreadable = true;
        assertThrows(IllegalStateException.class, this::problem);
    }
}
