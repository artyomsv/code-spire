package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.PullRequestSink;
import dev.codespire.contract.port.PullRequestSink.Proposal;
import dev.codespire.contract.port.PullRequestSink.ProposalState;
import dev.codespire.contract.work.WorkItemEvent.ClosureDelivery;
import dev.codespire.orchestrator.factory.MachineAccounts;
import dev.codespire.orchestrator.provider.ProviderClients;
import dev.codespire.orchestrator.provider.ScmProvider;
import dev.codespire.orchestrator.work.WorkSourceRegistry.Source;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** One fresh set of forge observations before taking the item lock. */
@ApplicationScoped
class WorkDeliveryVerifier {
    @Inject MachineAccounts accounts;
    @Inject ProviderClients clients;
    @Inject WorkScanWaits waits;

    enum Mode { DIRECT, SCAN, READMISSION }

    /** Null discards the entire attempt. An empty history needs no forge account. */
    @Transactional(Transactional.TxType.NOT_SUPPORTED)
    List<ClosureDelivery> verify(Source source, Map<Long, String> pulls, Mode mode) {
        if (pulls.isEmpty()) return List.of();
        try {
            ScmProvider account = accounts.resolve(source.repositoryId()).orElseThrow();
            PullRequestSink sink = clients.pullRequestSink(account);
            Runnable beforeRequest = () -> waits.proposal(source, account);
            if (mode == Mode.SCAN && pulls.size() > WorkProposalBatch.limit(source)) {
                return new WorkProposalBatch(sink, beforeRequest).verify(source, pulls);
            }
            return new Reads(source, sink, beforeRequest).individual(pulls, mode);
        } catch (WorkScanWaits.Paused paused) {
            throw paused;
        } catch (RuntimeException unavailable) {
            Instant retry = WorkRateWait.retryAtOf(unavailable);
            if (mode == Mode.SCAN && retry != null) {
                waits.rateLimited(source, retry);
                throw new WorkScanWaits.Paused();
            }
            return null;
        }
    }

    static ClosureDelivery confirmed(long number, String url, Proposal result) {
        if (result == null || result.ref() == null || result.ref().number() != number
                || !url.equals(result.ref().url())) return null;
        boolean merged = result.state() == ProposalState.MERGED;
        if (!merged && (result.state() != ProposalState.CLOSED || result.commit() != null)) return null;
        return new ClosureDelivery(number, url, merged);
    }

    private record Reads(Source source, PullRequestSink sink, Runnable beforeRequest) {
        List<ClosureDelivery> individual(Map<Long, String> pulls, Mode mode) {
            List<ClosureDelivery> evidence = new ArrayList<>();
            for (Map.Entry<Long, String> pull : pulls.entrySet()) {
                if (mode == Mode.SCAN) beforeRequest.run();
                Proposal result = sink.readProposal(source.repository(), pull.getKey()).orElseThrow();
                ClosureDelivery delivery = confirmed(pull.getKey(), pull.getValue(), result);
                if (delivery == null || (mode == Mode.READMISSION && delivery.merged())) return null;
                evidence.add(delivery);
            }
            return List.copyOf(evidence);
        }
    }
}
