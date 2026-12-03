package dev.codespire.orchestrator.factory;

import dev.codespire.contract.review.TokenType;
import dev.codespire.orchestrator.caps.CapRefusal;
import dev.codespire.orchestrator.caps.SpendGate;
import dev.codespire.orchestrator.llm.LlmModelPricer;
import dev.codespire.orchestrator.llm.LlmModelRegistry;

import java.util.List;

/**
 * The fakes a unit test needs to reach {@link RunFunding#fund} without a database: one method per collaborator, each
 * overriding exactly the method {@code fund} reaches (an un-overridden method would open a real database), each noting
 * in {@code reached} that it was asked. The credential pool (and, where no seat is free, the seat health) differs per
 * test, so the caller supplies it.
 */
final class RunFundingFixtures {

    private RunFundingFixtures() {
    }

    /** For a test whose seat path finds a seat or none is asked for: any seat health read fails the test. */
    static RunFunding funding(List<String> reached, HarnessCredentialPool pool) {
        return funding(reached, pool, new SeatRestStore() {
            @Override
            public PoolHealth seatHealth(String harness) {
                throw new AssertionError("this test reaches no seat health");
            }
        });
    }

    /** The seat health is the caller's too, for a test where no seat is free. */
    static RunFunding funding(List<String> reached, HarnessCredentialPool pool, SeatRestStore seatRests) {
        RunFunding funding = new RunFunding();
        funding.models = models(reached);
        funding.catalogues = catalogues(reached);
        funding.pricer = pricer(reached);
        funding.spend = spend(reached);
        funding.pool = pool;
        funding.seatRests = seatRests;
        return funding;
    }

    static LlmModelRegistry models(List<String> reached) {
        return new LlmModelRegistry() {
            @Override
            public boolean isDisabled(String model) {
                reached.add("models");
                return false;
            }
        };
    }

    static HarnessCatalogues catalogues(List<String> reached) {
        return new HarnessCatalogues() {
            @Override
            public Admission admit(String harness, String model, String effort) {
                reached.add("admit");
                return new Admission(null, "TEST-image");
            }
        };
    }

    static LlmModelPricer pricer(List<String> reached) {
        return new LlmModelPricer() {
            @Override
            public List<TokenType> unpricedTypes(String model, String harness) {
                reached.add("pricer");
                return List.of();
            }
        };
    }

    static SpendGate spend(List<String> reached) {
        return new SpendGate() {
            @Override
            public Decision decide() {
                reached.add("spend");
                return Decision.of(CapRefusal.allow());
            }
        };
    }
}
