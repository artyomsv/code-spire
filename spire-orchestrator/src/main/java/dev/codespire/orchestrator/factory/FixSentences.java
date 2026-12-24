package dev.codespire.orchestrator.factory;

import dev.codespire.contract.llm.HarnessPolicy;
import dev.codespire.orchestrator.caps.CapReachedException;
import dev.codespire.orchestrator.caps.CapRefusal;

import java.util.Map;
import java.util.Optional;

/**
 * Why a {@code /fix} cannot run, in words a person can act on. One place, because three readers show them: the refusal of
 * a command, the repository's Factory tab and the attention row. No sentence holds a value that moves while its cause
 * stays, apart from those of a refused command.
 */
final class FixSentences {

    static final String SWITCHED_OFF = "/fix is switched off for this repository. An administrator can switch it on in"
            + " Settings → Repositories, on the Factory tab.";

    static final String NO_BUILD_SETUP = "This repository has no build setup, and a /fix runs on it. Set it in"
            + " Settings → Repositories, on the Factory tab.";

    /** Never the review bot's account instead: a branch it pushed would be reviewed by nobody. */
    static final String NO_ACCOUNT = "This repository has no usable factory machine account: none is selected, it is"
            + " switched off, it has no login to authenticate a push as, or it is the same forge account as the review"
            + " bot. The review bot's credential is not used instead.";

    /** The permission of the person who types it is measured with the review bot's account, so without one nobody is allowed. */
    static final String NO_REVIEWER = "This repository has no usable reviewer account: none is selected, or it is switched"
            + " off. Without it nobody can be checked for permission to use /fix.";

    static final String REPOSITORY_OFF = "This repository is switched off, so nothing runs on it. Switch it on in"
            + " Settings → Repositories.";

    static final String OBSERVE_MODE = "The review mode of the deployment is Observe, which refuses every command. An"
            + " administrator can set Review mode to Active at the bottom of the sidebar.";

    private static final String RUN = "a fix run";

    private FixSentences() {
    }

    /** What the build setup itself lacks, or null when a fix could be tried on it. Reads nothing. */
    static String setupProblem(BuildDefaults.Defaults setup, Map<String, String> agentImages) {
        if (!setup.set()) {
            return NO_BUILD_SETUP;
        }
        // A setup stored before the rule existed; a save refuses it now.
        if (!HarnessPolicy.allowsBuilds(setup.harness())) {
            return "The '" + setup.harness() + "' harness of the build setup reviews pull requests only ("
                    + HarnessPolicy.HARNESS_REVIEWS_ONLY + "), so it cannot run a fix. Choose another harness in the build setup.";
        }
        String image = agentImages.get(setup.harness());
        if (image == null || image.isBlank()) {
            return "No agent image is configured for the '" + setup.harness()
                    + "' harness of the build setup, so a fix run has nothing to execute in.";
        }
        return null;
    }

    static String capReached(CapRefusal cap) {
        return cap.detail() + " — capacity returns as older usage ages out, or an operator can raise the cap in"
                + " Settings → General.";
    }

    /** The refusal of {@link RunFunding} in words, or empty for one that is a fault rather than a rule. */
    static Optional<String> of(IllegalStateException refusal, BuildDefaults.Defaults setup) {
        return switch (refusal) {
            case CapReachedException capped -> Optional.of(capReached(capped.refusal()));
            case SeatsRestingException resting -> Optional.of(resting.runRefusal());
            case KeyBudgetReachedException spent -> Optional.of(spent.runRefusal());
            case KeyAddressChangedException moved -> Optional.of(moved.runRefusal());
            case KeysUnavailableException none -> Optional.of(none.runRefusal(RUN));
            default -> ofToken(String.valueOf(refusal.getMessage()), setup);
        };
    }

    private static Optional<String> ofToken(String reason, BuildDefaults.Defaults setup) {
        String model = "the model '" + setup.model() + "' of the build setup";
        String harness = "the '" + setup.harness() + "' harness";
        String level = "the thinking level '" + setup.effort() + "' of the build setup";
        String[] parts = reason.split(":", 2);
        return Optional.ofNullable(switch (parts[0]) {
            case "model_disabled" -> capital(model) + " is switched off in the catalogue, so a fix run cannot call it.";
            case "catalogue_unavailable" -> "The model catalogue could not be read, so whether " + model + " may run is unknown.";
            case "model_not_run_by_harness" -> capital(harness) + " does not run " + model + ". Choose another model there.";
            case ToolchainImages.UNCONFIGURED -> "This deployment does not list the agent image '" + setup.toolchain()
                    + "' of the build setup, and no other image is used in its place. Choose another agent image there, or list the name again.";
            case "effort_unverifiable" -> capital(level) + " could not be checked: the run worker has not reported which"
                    + " models and levels the agent image of " + harness + " runs.";
            case "effort_not_offered" -> capital(harness) + " does not run " + model + " at " + level + ". Choose another level there.";
            // Pricing is after the run, so this is the last point at which a run that cannot be priced can be refused: its
            // charge would be UNKNOWN, which SUM() skips. The types are named, or an operator enters rates again that exist.
            case "model_pricing_incomplete" -> capital(model) + " has no price for "
                    + (parts.length > 1 ? parts[1].replace(",", ", ") : "every token type") + ", which " + harness
                    + " reports, so a fix run could not be counted against the spend cap.";
            case HarnessPolicy.SUBSCRIPTION_NOT_ALLOWED -> capital(harness) + " may not be paid with a subscription seat."
                    + " Choose an API key in the build setup.";
            case "subscription_unavailable" -> "The build setup pays with a subscription seat, and no signed-in "
                    + SeatSentences.harnessName(setup.harness()) + " seat can be used. No API key is used in its place."
                    + " Sign in a seat in Settings → AI providers.";
            case "subscription_unreadable" -> "The stored sign-in of the seat could not be read. Sign the seat in again in"
                    + " Settings → AI providers.";
            default -> null;
        });
    }

    private static String capital(String text) {
        return Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }
}
