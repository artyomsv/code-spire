package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.WorkItemIds;
import dev.codespire.worksource.TicketTitle;
import dev.codespire.worksource.WorkIssueLocation;
import dev.codespire.worksource.WorkIssueRef;
import dev.codespire.worksource.WorkPage;
import dev.codespire.worksource.WorkSource.ListedIssue;
import dev.codespire.worksource.WorkSourceException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A list can rule a factory label out. Only a ticket audit can establish who applied it. */
record WorkScanPage(WorkSourceRegistry.Source source, WorkPolicyRegistry.Policy policy, WorkPage<ListedIssue> page) {
    List<WorkIssueLocation> toVerify(Connection c, WorkIdleItems idle) throws SQLException {
        Map<String, WorkIssueLocation> pending = new LinkedHashMap<>();
        for (ListedIssue candidate : page.items()) {
            WorkIssueLocation issue = candidate.issue();
            WorkIssueRef ref = issue.ref();
            if (ref.type() != source.type() || !ref.origin().equals(source.origin())
                    || !ref.projectId().equals(source.projectId())) throw new WorkSourceException("Candidate is outside the source.");
            boolean unlabelled = candidate.completeLabels()
                    .map(labels -> Collections.disjoint(labels, policy.mappings().keySet())).orElse(false);
            if (!unlabelled || idle.isKnown(c, id(issue))) pending.putIfAbsent(ref.issueId(), issue);
        }
        return List.copyOf(pending.values());
    }

    /** Even a ticket that needs no individual read gets its new title and labels. */
    Map<String, TicketTitle> titles() {
        Map<String, TicketTitle> listed = new HashMap<>();
        for (ListedIssue candidate : page.items())
            if (candidate.title() != null) listed.put(id(candidate.issue()), candidate.title().labelled(candidate.labels()));
        return listed;
    }

    private String id(WorkIssueLocation issue) {
        return WorkItemIds.of(source.scm(), source.forgeOrigin(), source.repository(), issue.ref());
    }
}
