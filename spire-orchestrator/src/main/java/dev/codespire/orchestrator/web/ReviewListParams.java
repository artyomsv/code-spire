package dev.codespire.orchestrator.web;

import dev.codespire.orchestrator.readmodel.ReviewChip;
import dev.codespire.orchestrator.readmodel.ReviewListQuery;
import dev.codespire.orchestrator.readmodel.ReviewListQuery.PullRequests;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Response;

/** What a page of the reviews list is asked with. */
public class ReviewListParams {

    static final String FILTER_REFUSAL = "Use the filter all, reviewing, completed, failed or closed";

    @QueryParam("offset")
    String offset;

    @QueryParam("limit")
    String limit;

    /** A chip's id, or {@code all}. */
    @QueryParam("filter")
    String filter;

    @QueryParam("q")
    String search;

    @QueryParam("includeArchived")
    @DefaultValue("false")
    boolean includeArchived;

    /** Leaves out live reviews of merged and closed pull requests; an included archived review keeps any state. */
    @QueryParam("openOnly")
    @DefaultValue("false")
    boolean openOnly;

    /** One repository's key, as the page's {@code repositories} give it; every repository when absent. */
    @QueryParam("repo")
    String repository;

    ReviewListQuery query() {
        return new ReviewListQuery(PageParams.parse(offset, limit), chip(), search, includeArchived,
                openOnly ? PullRequests.OPEN : PullRequests.ANY_STATE, repository);
    }

    private ReviewChip chip() {
        if (filter == null || filter.isBlank() || ReviewChip.ALL.equals(filter)) {
            return null;
        }
        return ReviewChip.byId(filter).orElseThrow(() -> refused(FILTER_REFUSAL));
    }

    private static BadRequestException refused(String sentence) {
        return new BadRequestException(Response.status(Response.Status.BAD_REQUEST).entity(sentence).build());
    }
}
