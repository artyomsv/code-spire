package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.contract.command.RunCommand;
import io.quarkus.test.junit.QuarkusTest;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** A build whose worker died before it was ready, on an arm that has nothing of it any more. */
@QuarkusTest
class UnlistedBuildRecoveryTest extends HeldBuildCase {

    /** Such a build has no permit yet, so the recovery must not look for the publisher of one. */
    @Test
    void anAbandonedBuildThatNoListHasIsReportedAsOver() {
        RunCommand.ExecuteWorkRun build = fixture.command();
        runs.claim(build);
        fixture.runtime.isUnitKept = false;
        fixture.runtime.isListed = false;
        WorkspaceLeases later = new WorkspaceLeases() {
            @Override public Optional<Instant> staleBefore(Duration staleAfter) {
                return Optional.of(Instant.now().plus(Duration.ofHours(1)));
            }
        };
        later.dataSource = dataSource;
        fixture.builds.leases = later;

        fixture.builds.recover();

        assertEquals("finished", rowOf(build).state());
        assertEquals("SALVAGE_FAILED", failureOf(build).cause());
        assertEquals(Boolean.FALSE, failureOf(build).facts().pushed(), "a build with no permit cannot have pushed");
    }
}
