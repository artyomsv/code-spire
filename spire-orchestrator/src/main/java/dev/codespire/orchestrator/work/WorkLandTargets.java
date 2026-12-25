package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.PullRequestLander;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.factory.LandSettings;
import dev.codespire.orchestrator.factory.MachineAccounts;
import dev.codespire.orchestrator.provider.ProviderClients;
import dev.codespire.orchestrator.provider.ScmProvider;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.Optional;

/** Finds what a land pass works with: the repository, its FACTORY account's lander and its saved merge method. */
@ApplicationScoped
public class WorkLandTargets {
    @Inject WorkSourceRegistry sources;
    @Inject MachineAccounts accounts;
    @Inject ProviderClients clients;
    @Inject LandSettings settings;

    /** Null when the repository has no FACTORY account, or its forge cannot land. */
    WorkLandTarget of(WorkItemEvent item) {
        Optional<ScmProvider> resolved = accounts.resolve(item.repositoryId());
        if (resolved.isEmpty()) return null;
        ScmProvider account = resolved.orElseThrow();
        PullRequestLander lander = clients.pullRequestLander(account);
        if (!lander.available()) return null;
        RepoRef repo = sources.get(item.sourceId()).orElseThrow(() -> new IllegalStateException("Work source " + item.sourceId() + " is missing"))
                .repository();
        return new WorkLandTarget(lander, repo, settings.get(item.repositoryId()).mergeMethod(), account.botAccountId());
    }
}
