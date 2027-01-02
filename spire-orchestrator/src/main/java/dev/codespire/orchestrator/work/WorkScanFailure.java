package dev.codespire.orchestrator.work;

import dev.codespire.worksource.WorkSource;

/** Decide which failures belong to the ticket and which need a fresh source check. */
record WorkScanFailure(WorkSourceScanner.Check check, WorkEvidence observation) {
    boolean handle(WorkSourceScanner scanner, WorkScanClients clients) {
        var source = check.source();
        var access = observation.reading().access();
        if (observation.retryAt() != null) return scanner.rateLimited(source, observation.retryAt());
        if (access.probeRetryAt() != null) {
            clients.drop(source.id());
            return scanner.rateLimited(source, access.probeRetryAt());
        }
        if (access.sourceRefused()) {
            clients.drop(source.id());
            return scanner.unavailable(source.id(), "The tracker refused access to the source");
        }
        if (access.ticket() != WorkSource.Fetch.Refusal.NONE && access.check() != WorkTitleAccess.Check.LISTED) {
            clients.drop(source.id());
            return scanner.unavailable(source.id(), "The tracker did not confirm access to the source");
        }
        if (access.check() == WorkTitleAccess.Check.LISTED) {
            switch (access.ticket()) {
                case NOT_FOUND: return scanner.skip(check, "ticket returned HTTP 404");
                case GONE: return scanner.skip(check, "ticket returned HTTP 410");
                default: break;
            }
        }
        scanner.batch.setAside(source, check.candidate());
        if (check.candidate().stopped()) return true;
        clients.drop(source.id());
        return scanner.unavailable(source.id(), "Evidence collection failed: " + observation.failure());
    }
}
