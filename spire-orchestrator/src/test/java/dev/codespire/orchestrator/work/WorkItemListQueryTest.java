package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.orchestrator.web.ListPage;
import dev.codespire.worksource.*;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.ws.rs.BadRequestException;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-reader", roles = "spire-viewer")
class WorkItemListQueryTest extends WorkFixture {
    private record Expected(long total, List<String> ids, Map<String, Long> counts) {}

    @Test
    void defaultExcludesBeforePagingAndExplicitFiltersKeepGlobalCounts() throws Exception {
        String first = seed(1, "active", 3);
        String completed = seed(2, "completed", 2);
        String last = seed(3, "active", 1);
        List<String> excluded = excludedPair();
        Map<String, Long> counts = Map.of("all", 3L, "not_eligible", 2L, "active", 2L, "completed", 1L);

        Expected start = new Expected(3, List.of(first, completed), counts);
        checkPage(null, 0, start);
        checkPage("", 0, start);
        checkPage(" \t ", 0, start);
        checkPage(null, 2, new Expected(3, List.of(last), counts));
        checkPage("not_eligible", 0, new Expected(2, excluded, counts));
        checkPage("active", 0, new Expected(2, List.of(first, last), counts));
        checkPage(" active, not_eligible, active ", 0, new Expected(4, excluded, counts));
        checkPage(" active, not_eligible, active ", 2, new Expected(4, List.of(first, last), counts));
        checkPage("all", 0, new Expected(0, List.of(), counts));
    }

    @Test
    void allIsZeroWhenEveryItemIsIneligible() throws Exception {
        List<String> excluded = excludedPair();
        Map<String, Long> counts = Map.of("all", 0L, "not_eligible", 2L);
        checkPage(null, 0, new Expected(0, List.of(), counts));
        checkPage("not_eligible", 0, new Expected(2, excluded, counts));
    }

    @Test
    void limitsApplyAfterRemovingDuplicatesAndEmptyEntries() {
        String ten = "active,completed,failed,retired,stopped,suspended,waiting_approval,awaiting_input,not_eligible,capability_unavailable";
        checkPage(ten + ", , active", 0, new Expected(0, List.of(), Map.of("all", 0L)));
        assertThrows(BadRequestException.class, () -> list(0, ten + ",TEST-extra"));
        assertThrows(BadRequestException.class, () -> list(0, " , "));
    }

    private ListPage<WorkItemResource.View> list(int offset, String status) {
        var params = new WorkItemResource.WorkItemListParams();
        params.offset = Integer.toString(offset);
        params.limit = "2";
        params.status = status;
        params.repo = repository.toString();
        return resource.list(params);
    }

    private void checkPage(String status, int offset, Expected expected) {
        ListPage<WorkItemResource.View> page = list(offset, status);
        assertEquals(expected.ids(), page.items().stream().map(WorkItemResource.View::id).toList());
        assertEquals(expected.total(), page.total());
        assertEquals(expected.counts(), page.counts());
        assertEquals(offset, page.offset());
        assertEquals(2, page.limit());
    }

    private List<String> excludedPair() throws Exception {
        return List.of(seed(4, "not_eligible", 4), seed(5, "not_eligible", 4)).stream().sorted().toList();
    }

    private String seed(int number, String status, int seconds) throws Exception {
        WorkSourceRegistry.Source current = sources.get(source).orElseThrow();
        WorkIssueRef ref = new WorkIssueRef(current.type(), current.origin(), current.projectId(), "TEST-" + number);
        WorkIssueLocation location = new WorkIssueLocation(ref, "TEST-" + number, issue.link().resolve(Integer.toString(number)));
        CurrentLabel label = new CurrentLabel(LABEL, "900123", LabelEvent.Origin.AUDIT_TRAIL,
                "TEST-event-" + number, CurrentLabel.Reason.ATTRIBUTED);
        List<CurrentLabel> labels = status.equals("not_eligible") ? List.of() : List.of(label);
        String id = store.reconcile(current, policies.get(repository).revision(),
                new WorkEvidence(location, labels, null), "TEST-delivery-" + number);
        assertNotNull(id);
        extraItems.add(id);
        WorkItemEvent item = store.load(id);
        if (!status.equals(item.workflowStatus())) appendStatus(item, status);
        assertEquals(status, store.load(id).workflowStatus());
        executeWith("UPDATE work_item SET updated_at=? WHERE id=?", Timestamp.from(Instant.EPOCH.plusSeconds(seconds)), id);
        return id;
    }

    private void appendStatus(WorkItemEvent item, String status) {
        WorkItemEvent next = WorkItemLifecycle.state(item, status, "TEST-state", "TEST-transition", null, item.progress());
        QuarkusTransaction.requiringNew().run(() -> {
            try (Connection connection = dataSource.getConnection()) {
                store.appendDecision(connection, store.history(item.workItemId()), next, "TEST-list");
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
        });
    }
}
