package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import dev.codespire.runtime.PublicationKey;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;

/** Permits that were not taken, in memory. HeldBuildStoreTest proves the real ones on the database. */
class FakeDeclinedPermits extends DeclinedPermits {
    private final List<RunWorkStoreUnavailable> known = new ArrayList<>();
    private final List<RunWorkStoreUnavailable> owed = new ArrayList<>();
    /** Given back, and still kept by the arm: the last permit of each run. */
    private final Map<String, RunCommand.PublishWorkRun> uncleared = new HashMap<>();

    @Override boolean decline(RunCommand.PublishWorkRun request, String cause) {
        known.add(reportOf(request));
        return owed.add(reportOf(request, cause));
    }

    @Override boolean giveBack(RunCommand.PublishWorkRun request, String cause) {
        uncleared.put(request.runId(), request);
        return decline(request, cause);
    }

    @Override boolean giveBackUnstarted(RunCommand.PublishWorkRun request) {
        return giveBack(request, RunWorkStoreUnavailable.PUBLISHER_NOT_READY);
    }

    @Override boolean giveBackOwn(RunCommand.PublishWorkRun request, String ownerId, String cause) {
        return giveBack(request, cause);
    }

    @Override void clearGivenBack(String runId, BiConsumer<PublicationKey, UUID> takeBack) {
        RunCommand.PublishWorkRun left = uncleared.get(runId);
        if (left != null) {
            takeBack.accept(new PublicationKey(left.permit().work().publicationKey()), left.permit().deliveryAttemptId());
            uncleared.remove(runId);
        }
    }

    /** One host has them all here. TwoHostsGiveBackTest has the others. */
    @Override void clearEarlier(RunCommand.PublishWorkRun request, BiConsumer<PublicationKey, UUID> takeBack) {
    }

    /** Each pass on Docker asks this, and there are no tables here. */
    @Override List<Left> leftHere() {
        return uncleared.values().stream().map(left -> new Left(left.runId(), left.permit().deliveryAttemptId())).toList();
    }

    @Override DeclinedRows.Standing standing(RunCommand.PublishWorkRun request) {
        return new DeclinedRows.Standing(known.contains(reportOf(request)), 0);
    }

    @Override List<RunWorkStoreUnavailable> unreported(UnsentRows chosen) {
        return ofChosen(owed, chosen);
    }

    /** What the database answers to {@link UnsentRows}, from memory. */
    static <T extends RunResult> List<T> ofChosen(List<T> unsent, UnsentRows chosen) {
        return unsent.stream().filter(result -> chosen.isOfAnyRun() || chosen.runIds().contains(result.runId())).toList();
    }

    @Override void reported(RunWorkStoreUnavailable report) {
        owed.remove(report);
    }

    /** The store gave no answer. */
    static RunWorkStoreUnavailable reportOf(RunCommand.PublishWorkRun request) {
        return reportOf(request, null);
    }

    static RunWorkStoreUnavailable reportOf(RunCommand.PublishWorkRun request, String cause) {
        return new RunWorkStoreUnavailable(request.runId(), request.permit().deliveryAttemptId(), request.permit().issuedAt(), cause);
    }
}
