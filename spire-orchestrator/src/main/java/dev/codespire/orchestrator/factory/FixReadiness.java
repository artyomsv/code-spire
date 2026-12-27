package dev.codespire.orchestrator.factory;

import dev.codespire.contract.work.PayWith;
import dev.codespire.orchestrator.policy.ReviewPolicy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Why a {@code /fix} on a repository would be refused before anyone types one: for the repository's Factory tab and the
 * attention row (artyomsv/code-spire#625).
 *
 * <p>It only reads. Asking {@link RunFunding#fund} would pick a key, which is a write, and would decrypt it.
 *
 * <p>Only what a person must repair is a problem. A resting seat or key, a spent budget and a reached cap end on their
 * own, and each has an attention row; the refusal of the command names them. So no problem is not a promise that the next
 * {@code /fix} runs.
 */
@ApplicationScoped
public class FixReadiness {

    @Inject
    FactoryConfig config;

    @Inject
    FixSetups setups;

    @Inject
    RunFunding funding;

    @Inject
    HarnessCredentialPool pool;

    @Inject
    HarnessKeyHealth keys;

    @Inject
    ReviewPolicy policy;

    /** The first problem of one repository, or empty when a person has nothing to repair. */
    public Optional<String> problem(UUID repository) {
        return setups.find(repository).flatMap(setup -> sweep().problem(setup));
    }

    /** For many repositories at once: what they share is read one time. */
    Sweep sweep() {
        return new Sweep();
    }

    /** What a {@code /fix} is asked to run with: the build setup, whole. */
    static RunFunding.Choice choiceOf(BuildDefaults.Defaults setup) {
        return new RunFunding.Choice(setup.harness(), setup.model(), setup.effort(),
                PayWith.SUBSCRIPTION.equals(setup.payWith()), setup.toolchain());
    }

    /** The answers of one moment. Made for one reading and never kept, so it cannot give an old answer. */
    final class Sweep {

        private final Map<RunFunding.Choice, Optional<String>> payments = new HashMap<>();
        private Boolean observing;

        /**
         * What the repository lacks first: the build setup, the accounts, then the model and its payment. The deployment's
         * mode is last, because it is the same sentence for every repository and would hide what each one lacks.
         *
         * @throws IllegalStateException when a read failed, which says nothing about the repository
         */
        Optional<String> problem(FixSetup setup) {
            String own = ownProblem(setup);
            if (own != null) {
                return Optional.of(own);
            }
            return payments.computeIfAbsent(choiceOf(setup.build()), ignored -> paymentProblem(setup.build()))
                    .or(this::observeMode);
        }

        private Optional<String> observeMode() {
            if (observing == null) {
                observing = policy.observeOnly();
            }
            return observing ? Optional.of(FixSentences.OBSERVE_MODE) : Optional.empty();
        }
    }

    /** What the rows of the repository say, or null. Asks nothing more. */
    private String ownProblem(FixSetup setup) {
        if (!setup.repository().enabled()) {
            return FixSentences.REPOSITORY_OFF;
        }
        String build = FixSentences.setupProblem(setup.build(), config.configuredAgentImages());
        if (build != null) {
            return build;
        }
        if (!canPush(setup)) {
            return FixSentences.NO_ACCOUNT;
        }
        // Also for a person with an explicit allow: FixPermissionService refuses every command without a usable reviewer.
        return setup.reviewer() == null || !setup.reviewer().usable() ? FixSentences.NO_REVIEWER : null;
    }

    /** The rule of {@link MachineAccounts#resolve}, which decrypts the token, over what the rows show. */
    private static boolean canPush(FixSetup setup) {
        FixSetup.Account account = setup.factory();
        return account != null && account.usable() && MachineAccounts.canAuthenticateAPush(account.login())
                && !isTheReviewer(setup);
    }

    /**
     * An edit of an account can give it the identity of the other role, which only a save of the repository compares.
     * The account is then refused, also when the reviewer's registration is switched off.
     */
    private static boolean isTheReviewer(FixSetup setup) {
        String identity = setup.factory().identity();
        return identity != null && !identity.isBlank() && setup.reviewer() != null
                && identity.equals(setup.reviewer().identity());
    }

    private Optional<String> paymentProblem(BuildDefaults.Defaults build) {
        try {
            funding.admissible(choiceOf(build));
            requirePayment(build);
            return Optional.empty();
        } catch (IllegalStateException refusal) {
            return Optional.of(FixSentences.of(refusal, build).orElseThrow(() -> refusal));
        }
    }

    /** Throws what {@link RunFunding#fund} would, for a seat or a key that a person must bring. */
    private void requirePayment(BuildDefaults.Defaults setup) {
        if (choiceOf(setup).subscription()) {
            if (!pool.hasSubscription(setup.harness())) {
                throw new IllegalStateException("subscription_unavailable");
            }
            return;
        }
        PoolHealth health = keys.of(setup.harness());
        if (health.members() > 0 && !health.exhausted()) {
            return;
        }
        switch (health.whyNothingIsAvailable()) {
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
