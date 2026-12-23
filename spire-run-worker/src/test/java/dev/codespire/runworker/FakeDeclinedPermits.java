package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import java.util.ArrayList;
import java.util.List;

/** Permits that were not taken, in memory. HeldBuildStoreTest proves the real ones on the database. */
class FakeDeclinedPermits extends DeclinedPermits {
    private final List<RunWorkStoreUnavailable> known = new ArrayList<>();
    private final List<RunWorkStoreUnavailable> owed = new ArrayList<>();

    @Override boolean decline(RunCommand.PublishWorkRun request) {
        known.add(reportOf(request));
        return owed.add(reportOf(request));
    }

    @Override boolean giveBack(RunCommand.PublishWorkRun request) {
        return decline(request);
    }

    @Override boolean isDeclined(RunCommand.PublishWorkRun request) {
        return known.contains(reportOf(request));
    }

    @Override List<RunWorkStoreUnavailable> unreported() {
        return List.copyOf(owed);
    }

    @Override void reported(RunWorkStoreUnavailable report) {
        owed.remove(report);
    }

    static RunWorkStoreUnavailable reportOf(RunCommand.PublishWorkRun request) {
        return new RunWorkStoreUnavailable(request.runId(), request.permit().deliveryAttemptId(), request.permit().issuedAt());
    }
}
