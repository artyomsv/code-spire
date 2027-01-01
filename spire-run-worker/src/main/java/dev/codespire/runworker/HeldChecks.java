package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.VerifyRun;
import dev.codespire.runtime.VerifyUnitSpec;

import java.time.Duration;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * Runs the checks of one verify in the runtime. When they have tools, their images come first, and the time for that is taken
 * from the verify's limit.
 */
final class HeldChecks {

    /** With less than this the checks could only time out, and a pod counts its limit in whole seconds. */
    private static final Duration LEAST_TIME = Duration.ofSeconds(1);

    private static final VerifyRun NO_IMAGE = new VerifyRun(null, VerifyRun.Prepare.NO_IMAGE, List.of(), false);

    private static final VerifyRun OUT_OF_TIME = new VerifyRun(null, VerifyRun.Prepare.FAILED, List.of(), true);

    /** A held build that waits on this worker's daemon. */
    record Kept(PublicationRuntime runtime, RunHandle unit, RunCommand.ExecuteWorkRun build) {
    }

    private final HeldUnitSuccessors successors;

    private final CheckImages images;

    private final BooleanSupplier isAbandoned;

    HeldChecks(HeldUnitSuccessors successors, CheckImages images, BooleanSupplier isAbandoned) {
        this.successors = successors;
        this.images = images;
        this.isAbandoned = isAbandoned;
    }

    /** @param mayGoOn whether the build is still wanted and the check is still this worker's */
    VerifyRun run(Kept kept, RunCommand.VerifyWork command, BooleanSupplier mayGoOn) {
        return command.hasTools() ? withTools(kept, command, mayGoOn)
                : verify(kept, successors.verifyUnit(kept.build(), command), mayGoOn);
    }

    private VerifyRun withTools(Kept kept, RunCommand.VerifyWork command, BooleanSupplier mayGoOn) {
        successors.requireTimeLimit(command);
        long deadline = System.nanoTime() + Duration.ofSeconds(command.timeoutSeconds()).toNanos();
        BooleanSupplier isWanted = () -> !isAbandoned.getAsBoolean() && mayGoOn.getAsBoolean();
        CheckImages.Resolved resolved;
        try {
            resolved = images.resolve(command, kept.build().execution().agentImage(), isWanted);
        } catch (NoCheckImages none) {
            return switch (none.why()) {
                case UNAVAILABLE -> NO_IMAGE;
                case OUT_OF_TIME -> OUT_OF_TIME;
                case NOT_WANTED -> WorkVerifyWorker.COULD_NOT_RUN;
            };
        }
        // Asked again: that can take minutes, and an arm prepares, with a credential, before it asks for itself.
        if (!isWanted.getAsBoolean()) {
            return WorkVerifyWorker.COULD_NOT_RUN;
        }
        Duration left = Duration.ofNanos(deadline - System.nanoTime());
        if (left.compareTo(LEAST_TIME) < 0) {
            return OUT_OF_TIME;
        }
        return verify(kept, successors.verifyUnit(kept.build(), command, resolved).withTimeout(left), mayGoOn);
    }

    private static VerifyRun verify(Kept kept, VerifyUnitSpec unit, BooleanSupplier mayGoOn) {
        return kept.runtime().verifyHeld(kept.unit(), new PublicationKey(kept.build().work().publicationKey()), unit, mayGoOn);
    }
}
