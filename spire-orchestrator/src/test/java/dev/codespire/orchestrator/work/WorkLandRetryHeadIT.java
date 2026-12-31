package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;

@QuarkusTest
@TestSecurity(user = "TEST-land-admin", roles = "spire-admin")
class WorkLandRetryHeadIT extends WorkLandRetryFixture {
    enum Missing { EXECUTION, PULL_REQUEST }

    @ParameterizedTest @EnumSource(Missing.class)
    void retryNeedsADeliveredExecution(Missing missing) throws Exception {
        String id = handedBlocked();
        WorkItemEvent item = store.load(id);
        WorkExecution run = item.progress().execution();
        WorkExecution incomplete = missing == Missing.EXECUTION ? null
                : new WorkExecution(run.runId(), run.build(), run.head(), run.verificationAttempt(), run.verification(), null, null);
        append(id, WorkItemLifecycle.state(item, item.workflowStatus(), item.reason(), "TEST-incomplete", null,
                item.progress().withExecution(incomplete)));
        List<EventEnvelope> history = store.history(id);
        retry(id, "TEST-retry").statusCode(409).body("reason", is("retry_land_unavailable"));
        assertEquals(history, store.history(id));
    }

    @Test void retryRefusesAnUnreadablePullRequestWithoutOpeningAGate() throws Exception {
        String id = handedBlocked();
        List<EventEnvelope> history = store.history(id);
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(aResponse().withStatus(404)));
        retry(id, "TEST-retry").statusCode(503).body("reason", is("retry_land_head_unavailable"));
        assertEquals(history, store.history(id));
    }

}
