package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.settings.CheckLogLimit;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** The saved CI log limit is the one a repair reads with: an error beyond it is not seen, and a larger limit finds it. */
@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkReviewCheckLogLimitIT extends WorkReviewChecksFixture {
    @Inject WorkReviewChecks checks;
    @Inject CheckLogLimit limit;

    @AfterEach void clearLimit() {
        limit.set(null);
    }

    @Test void theSavedLimitDecidesWhatARepairSees() throws Exception {
        WorkItemEvent item = store.load(delivered(61));
        String log = "src/Main.ts:7 error TS9999: TEST\n" + "TEST noise line\n".repeat(1_280);
        assertTrue(log.length() > 16 * 1024 && log.length() < 32 * 1024);
        gateReads(HEAD);
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/actions/jobs/11/logs")).willReturn(ok(log)));
        List<FailedCheck> red = List.of(new FailedCheck("TEST-types", "failure", "", "", List.of(), "11"));

        limit.set(16);
        WorkReviewChecks.Evidence small = checks.read(item, red);
        assertEquals(WorkReviewChecks.Outcome.UNLOCATED, small.outcome());
        assertEquals(new CheckLogNotice(HEAD, 16, 1, 1, (long) log.length()), small.logs());

        limit.set(32);
        WorkReviewChecks.Evidence large = checks.read(item, red);
        assertEquals("src/Main.ts:7 error TS9999", large.targets().getFirst().message());
        assertEquals(new CheckLogNotice(HEAD, 32, 1, 0, null), large.logs());
    }
}
