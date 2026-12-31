package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.PullRequestSink;
import dev.codespire.contract.work.WorkItemEvent.ClosureDelivery;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Never carry forge evidence across attempts. A pull can reopen without changing the item. */
final class WorkProposalBatch {
    private static final int SIZE = PullRequestSink.MAX_PROPOSALS_PER_READ;

    private WorkProposalBatch() {}

    static int limit(WorkSourceRegistry.Source source) {
        // A paused candidate resumes without another list page. A title round can run first,
        // then a cold client must open and read the ticket before the first proposal.
        var type = source.type();
        return WorkScanWaits.scanShare(type) - WorkTitleRecheck.mostRequests(type, WorkTitleRecheck.TICKETS_PER_PASS)
                - type.requestsToOpen() - 1;
    }

    static List<ClosureDelivery> verify(WorkSourceRegistry.Source source, Map<Long, String> pulls,
                                        PullRequestSink sink, Runnable beforeRequest) {
        // A history that cannot fit even in a fresh window must not pin the scan checkpoint.
        if (pulls.size() > SIZE * limit(source)) return null;
        List<ClosureDelivery> evidence = new ArrayList<>();
        var numbers = new ArrayList<>(pulls.keySet());
        for (int start = 0; start < numbers.size(); start += SIZE) {
            var batch = numbers.subList(start, Math.min(start + SIZE, numbers.size()));
            beforeRequest.run();
            var results = sink.readEndedProposals(source.repository(), batch);
            if (results.size() != batch.size()) return null;
            for (long number : batch) {
                var delivery = WorkDeliveryVerifier.confirmed(number, pulls.get(number), results.get(number));
                if (delivery == null) return null;
                evidence.add(delivery);
            }
        }
        return List.copyOf(evidence);
    }
}
