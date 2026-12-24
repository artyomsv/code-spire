package dev.codespire.orchestrator.work;

import dev.codespire.orchestrator.web.PageParams;
import dev.codespire.orchestrator.web.SearchText;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.QueryParam;
import java.util.Arrays;

/** The page and the filters of the Work items list. A read has them in its query, a search in its body ({@link WorkItemSearchRequest}). */
public class WorkItemListParams {
    @QueryParam("offset") String offset;
    @QueryParam("limit") String limit;
    @QueryParam("status") String status;
    @QueryParam("repo") String repo;

    /** @param search what the items must have, or null for every item */
    WorkItemSnapshot.Query query(SearchText search) {
        return new WorkItemSnapshot.Query(PageParams.parse(offset, limit), statuses(), repo, search);
    }

    // Grouped filters such as "Needs you" name several workflow statuses.
    private String[] statuses() {
        if (status == null || status.isBlank()) return null;
        String[] values = Arrays.stream(status.split(",")).map(String::trim)
                .filter(value -> !value.isEmpty()).distinct().toArray(String[]::new);
        if (values.length == 0 || values.length > 10)
            throw new BadRequestException("Name between one and ten workflow statuses");
        return values;
    }
}
