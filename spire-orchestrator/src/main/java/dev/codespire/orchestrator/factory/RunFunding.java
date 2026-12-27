package dev.codespire.orchestrator.factory;

import dev.codespire.contract.llm.HarnessPolicy;
import dev.codespire.orchestrator.caps.CapReachedException;
import dev.codespire.orchestrator.caps.SpendGate;
import dev.codespire.orchestrator.llm.LlmModelPricer;
import dev.codespire.orchestrator.llm.LlmModelRegistry;
import dev.codespire.orchestrator.provider.ScmProvider;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Who a work item's run is dispatched as and how it pays, asked the same way for a build and for a specification or
 * plan run (M4 slice 3): the FACTORY account, locked before it is read; the model, the image the harness runs it on,
 * the price list, the deployment's caps (API-paid runs only), and a seat or a key. Each refusal is the rule's own reason.
 *
 * <p>Extracted from {@link WorkRunAssembly} rather than copied: two copies of "may this run be bought" would drift, and
 * the one that drifted would be the one a draft run passes and a build refuses, after the draft was paid for.
 */
@ApplicationScoped
public class RunFunding {
    private static final Logger LOG = Logger.getLogger(RunFunding.class);

    @Inject MachineAccounts accounts;
    @Inject HarnessCredentialPool pool;
    @Inject SeatRestStore seatRests;
    @Inject SpendGate spend;
    @Inject LlmModelPricer pricer;
    @Inject LlmModelRegistry models;
    @Inject HarnessCatalogues catalogues;

    /**
     * What a run is asked to run with, and whether a subscription seat pays for it.
     *
     * @param toolchain the toolchain image the preparation bound, or the build setup names for a {@code /fix}; null for the harness's own image
     */
    public record Choice(String harness, String model, String effort, boolean subscription, String toolchain) {
        /** A run that never compiles: a specification, a plan, a review or a reply uses the harness's own image. */
        public Choice(String harness, String model, String effort, boolean subscription) {
            this(harness, model, effort, subscription, null);
        }
    }

    /** The pool member that pays, what the agent is handed, and the exact image the checked list was read from. */
    public record Funded(HarnessCredentialPool.PoolMember member, String handedOver, String image) {}

    /** The FACTORY account, locked first, including when the tracker and factory accounts differ. Caller holds the item lock. */
    public ScmProvider account(Connection c, UUID repository) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT p.id FROM repository_account a JOIN scm_provider p ON p.id=a.account_id WHERE a.repository_id=? AND a.role='FACTORY' FOR UPDATE OF p")) {
            ps.setObject(1, repository);
            try (ResultSet rs = ps.executeQuery()) { if (!rs.next()) throw new IllegalStateException("factory_account_unavailable"); }
        }
        return accounts.resolve(repository).orElseThrow(() -> new IllegalStateException("factory_account_unavailable"));
    }

    /**
     * Every type the chosen harness can report must have a rate or a not-billed assertion. Asking only about INPUT and
     * OUTPUT is what let item 36 start, spend, report CACHED_INPUT and REASONING, and stop with a cost nobody could
     * account for. A subscription is not priced per token, so the price list neither enables nor blocks it.
     *
     * <p>The deployment's caps (spend and calls) bind API-paid work only: a run on a subscription seat is never
     * refused by them (operator decision 2026-12-02, design §5.7 amended). The seat's own vendor limits bound it, and
     * the cap window does not count a seat's charges either ({@code SpendWindow}). Before this, a seat's zero-cost
     * calls filled the call cap and every seat review was refused as if money had run out.
     *
     * @param work what the run is for, such as a work item's id: only for the log
     * @throws IllegalStateException naming the refusal
     */
    public Funded fund(Choice choice, String work) {
        HarnessCatalogues.Admission admission = admissible(choice);
        if (!choice.subscription()) refuseOverTheCaps(work);
        HarnessCredentialPool.PoolMember member = choice.subscription() ? pickSeat(choice.harness()) : pickKey(choice.harness());
        // The agent gets the sign-in with its refresh token emptied; the whole file stays here, encrypted.
        String handedOver = choice.subscription() ? SignInFiles.forAgent(member.apiKey()) : member.apiKey();
        return new Funded(member, handedOver, admission.image());
    }

    /**
     * The checks of {@link #fund} that only read and that time does not change: what the harness, the model, the level and
     * the price list allow. {@link FixReadiness} asks them before anybody types a command.
     *
     * @throws IllegalStateException naming the refusal
     */
    HarnessCatalogues.Admission admissible(Choice choice) {
        // First, before anything is asked: a choice stored before the refusal existed, or a dispatch made by hand,
        // reaches this point as it is.
        // NOT ALLOWED — kept for history only. Anthropic's terms forbid a third-party product to route requests
        // through a Claude subscription or to hold claude.ai tokens:
        // https://code.claude.com/docs/en/legal-and-compliance (read 2026-11-08). Claude Code pays with an API key.
        if (choice.subscription() && !HarnessPolicy.allowsSubscription(choice.harness()))
            throw new IllegalStateException(HarnessPolicy.SUBSCRIPTION_NOT_ALLOWED);
        try { if (!choice.subscription() && models.isDisabled(choice.model())) throw new IllegalStateException("model_disabled"); }
        catch (LlmModelRegistry.CatalogueUnavailable unreadable) { throw new IllegalStateException("catalogue_unavailable"); }
        // Approved against the image the harness ran then; it may run another by now (§6A.4b).
        HarnessCatalogues.Admission admission = catalogues.admit(new HarnessImage(choice.harness(), choice.toolchain()),
                choice.model(), choice.effort());
        if (admission.refusal() != null) throw new IllegalStateException(admission.refusal());
        if (!choice.subscription()) {
            java.util.List<dev.codespire.contract.review.TokenType> unpriced = pricer.unpricedTypes(choice.model(), choice.harness());
            if (!unpriced.isEmpty()) throw new IllegalStateException("model_pricing_incomplete:"
                    + unpriced.stream().map(Enum::name).collect(Collectors.joining(",")));
        }
        return admission;
    }

    /** A cap that fired names its own axis and figure: the call cap and the spend cap are raised in different fields. */
    private void refuseOverTheCaps(String work) {
        SpendGate.Decision cap = spend.decide();
        if (cap.refused()) throw new CapReachedException(cap.refusal());
        // Not refused: a refusal on a failed read turns an outage into something that reads as policy. A run is a container
        // with a wall clock, so the log says it too, not only the attention panel. No key is picked yet.
        if (cap.ledgerUnreadable()) LOG.warnf("The spend cap did not bind the run for %s: the usage ledger could not be read", work);
    }

    private HarnessCredentialPool.PoolMember pickSeat(String harness) {
        return pool.selectSubscription(harness).orElseThrow(() -> noSeat(harness));
    }

    /** Resting seats are refused with the time they return; never a key in their place. */
    private IllegalStateException noSeat(String harness) {
        PoolHealth seats;
        try {
            seats = seatRests.seatHealth(harness);
        } catch (RuntimeException unreadable) {
            return new IllegalStateException("subscription_unavailable");
        }
        if (seats.returnsAt() != null) return new SeatsRestingException(harness, seats.returnsAt());
        return new IllegalStateException("subscription_unavailable");
    }

    /** A key of the harness's own vendor: another vendor's key would be refused by its endpoint. */
    private HarnessCredentialPool.PoolMember pickKey(String harness) {
        return switch (HarnessKeys.select(pool, harness)) {
            case HarnessCredentialPool.Selection.Chosen chosen -> chosen.member();
            // Its own refusal, because its own act ends it: raise a budget. No seat and no other vendor pays instead.
            case HarnessCredentialPool.Selection.OverBudget over -> throw HarnessKeys.budgetReached(harness, over.resetsAt());
            case HarnessCredentialPool.Selection.AddressChanged ignored -> throw HarnessKeys.addressChanged(harness);
            case HarnessCredentialPool.Selection.Resting resting -> throw new KeysUnavailableException(harness, resting);
            case HarnessCredentialPool.Selection.AllRejected rejected -> throw new KeysUnavailableException(harness, rejected);
            case HarnessCredentialPool.Selection.Empty empty -> throw new KeysUnavailableException(harness, empty);
        };
    }
}
