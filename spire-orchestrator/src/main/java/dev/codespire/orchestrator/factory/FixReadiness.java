package dev.codespire.orchestrator.factory;

import dev.codespire.contract.llm.HarnessPolicy;
import dev.codespire.contract.work.PayWith;
import dev.codespire.orchestrator.provider.ProviderRole;
import dev.codespire.orchestrator.provider.ProviderView;
import dev.codespire.orchestrator.repository.RepositoryAccounts;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.Optional;
import java.util.UUID;

/**
 * Why a {@code /fix} on a repository would be refused before anyone types one: for the repository's Factory tab and the
 * attention row (artyomsv/code-spire#625).
 *
 * <p>It only reads. Asking {@link RunFunding#fund} would pick a key, which is a write, and would decrypt it.
 *
 * <p>Only what a person must repair is a problem. A resting seat or key, a spent budget and a reached cap end on their
 * own, and each has an attention row; the refusal of the command names them.
 */
@ApplicationScoped
public class FixReadiness {

    @Inject
    FactoryConfig config;

    @Inject
    BuildDefaults builds;

    @Inject
    RunFunding funding;

    @Inject
    HarnessCredentialPool pool;

    @Inject
    RepositoryAccounts accounts;

    /** The first problem, in the order the dispatch would meet it, or empty when a {@code /fix} can run. */
    public Optional<String> problem(UUID repository) {
        BuildDefaults.Defaults setup = builds.get(repository);
        String missing = FixSentences.setupProblem(setup, config.configuredAgentImages());
        if (missing != null) {
            return Optional.of(missing);
        }
        if (!canPush(repository)) {
            return Optional.of(FixSentences.NO_ACCOUNT);
        }
        try {
            funding.admissible(choiceOf(setup));
            requirePayment(setup);
            return Optional.empty();
        } catch (IllegalStateException refusal) {
            return Optional.of(FixSentences.of(refusal, setup).orElseThrow(() -> refusal));
        }
    }

    /** What a {@code /fix} is asked to run with: the build setup, whole. */
    static RunFunding.Choice choiceOf(BuildDefaults.Defaults setup) {
        return new RunFunding.Choice(setup.harness(), setup.model(), setup.effort(),
                PayWith.SUBSCRIPTION.equals(setup.payWith()));
    }

    /** The rule the Repositories screen applies, over the view: {@link MachineAccounts#resolve} decrypts the token. */
    private boolean canPush(UUID repository) {
        return accounts.registration(repository, ProviderRole.FACTORY).filter(ProviderView::enabled)
                .filter(account -> MachineAccounts.canAuthenticateAPush(account.botUsername()))
                .filter(account -> !isTheReviewer(repository, account.botAccountId())).isPresent();
    }

    /**
     * An edit of an account can give it the identity of the other role, which only a save of the repository compares.
     * {@link RepositoryAccounts#resolve} then refuses the account, also when the reviewer's registration is switched off.
     */
    private boolean isTheReviewer(UUID repository, String identity) {
        return identity != null && !identity.isBlank() && accounts.registration(repository, ProviderRole.REVIEWER)
                .filter(reviewer -> identity.equals(reviewer.botAccountId())).isPresent();
    }

    /** Throws what {@link RunFunding#fund} would, for a seat or a key that a person must bring. */
    private void requirePayment(BuildDefaults.Defaults setup) {
        if (choiceOf(setup).subscription()) {
            if (!pool.hasSubscription(setup.harness())) {
                throw new IllegalStateException("subscription_unavailable");
            }
            return;
        }
        PoolHealth keys = pool.keyHealth(HarnessPolicy.keyKind(setup.harness()));
        if (keys.members() > 0 && !keys.exhausted()) {
            return;
        }
        switch (keys.whyNothingIsAvailable()) {
            case HarnessCredentialPool.Selection.AddressChanged ignored -> throw HarnessKeys.addressChanged(setup.harness());
            case HarnessCredentialPool.Selection.AllRejected rejected -> throw new KeysUnavailableException(setup.harness(), rejected);
            case HarnessCredentialPool.Selection.Empty empty -> throw new KeysUnavailableException(setup.harness(), empty);
            // They come back at a time of their own.
            case HarnessCredentialPool.Selection.Resting ignored -> { }
            case HarnessCredentialPool.Selection.OverBudget ignored -> { }
            case HarnessCredentialPool.Selection.Chosen ignored -> { }
        }
    }
}
