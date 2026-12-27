package dev.codespire.orchestrator.work;

import dev.codespire.orchestrator.web.SearchText;

/**
 * A search of the Work items list, as the body of a POST that changes nothing. The words can quote a ticket, and web servers
 * and proxies write the address of a request to their logs, but not its body.
 *
 * @param q plain text to find in the ticket number, the title and the label names (docs/CONTRACT.md); the other parts are
 *          those of {@link WorkItemListParams}, in the same form
 */
public record WorkItemSearchRequest(String q, String offset, String limit, String status, String repo) {

    WorkItemSnapshot.Query query() {
        WorkItemListParams page = new WorkItemListParams();
        page.offset = offset;
        page.limit = limit;
        page.status = status;
        page.repo = repo;
        return page.query(SearchText.parse(q));
    }

    /** Without the words, so a log line that names the request does not show them. */
    @Override
    public String toString() {
        return "WorkItemSearchRequest";
    }
}
