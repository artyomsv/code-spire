package dev.codespire.orchestrator.factory;

import dev.codespire.contract.work.AgentInternet;

import java.util.UUID;

/**
 * What decides whether a {@code /fix} may run on one repository and what it runs with, as it was at one moment
 * ({@link FixSetups}). No secret is in it.
 *
 * @param switchedOn the repository's {@code /fix} switch; no row is off
 * @param build      the build setup a fix runs on; {@link BuildDefaults.Defaults#none()} when there is none
 * @param internet   what the agent may open; null for as installed
 * @param factory    the account a fix pushes as, or null when none is selected
 * @param reviewer   the account that measures who may type {@code /fix}, or null when none is selected
 */
public record FixSetup(Repository repository, boolean switchedOn, BuildDefaults.Defaults build, AgentInternet internet,
                       Account factory, Account reviewer) {

    /** @param enabled false when the whole repository is switched off, so no account of it resolves */
    public record Repository(UUID id, String name, String scmType, String forgeOrigin, boolean enabled) {

        /** Tells two repositories with one name on two forges apart. */
        String label() {
            return name + " (" + scmType + ", " + forgeOrigin + ")";
        }
    }

    /**
     * @param usable   switched on, and of the repository's forge and role: what {@code RepositoryAccounts.resolve} asks
     * @param identity the forge's id of the account; null or blank when it is not known
     */
    public record Account(boolean usable, String login, String identity) {
    }
}
