package dev.codespire.orchestrator.work;

import dev.codespire.worksource.LabelEvent;
import dev.codespire.worksource.TicketTitle;
import dev.codespire.worksource.WorkIssueLocation;
import dev.codespire.worksource.WorkPage;
import dev.codespire.worksource.WorkSource;
import dev.codespire.worksource.WorkSourceException;
import dev.codespire.worksource.WorkTicket;
import java.time.Duration;
import java.util.List;
import java.util.Set;

/** A tracker of one ticket that answers after something else has happened. */
final class SlowTracker implements WorkSource {
    static final String CONFIDENTIAL = "TEST-confidential";

    private final WorkIssueLocation ticket;
    Runnable meanwhile = () -> { };
    boolean refuses;
    /** The list answers at once and names nothing, whatever the ticket does. */
    boolean listAnswers;
    /** The list leaves the ticket out. */
    boolean omits;

    SlowTracker(WorkIssueLocation ticket) {
        this.ticket = ticket;
    }

    @Override
    public Fetch fetch(WorkIssueLocation ignored) {
        meanwhile.run();
        return refuses ? new Fetch.Unavailable("TEST-refused", true, null)
                : new Fetch.Found(new WorkTicket(ticket, WorkItemTitleFixture.RENAMED, "TEST-body", "open", Set.of(CONFIDENTIAL),
                WorkItemTitleFixture.CHANGED.plus(Duration.ofMinutes(5))));
    }

    @Override
    public WorkPage<ListedIssue> listedIssues(String cursor) {
        if (listAnswers) return new WorkPage<>(List.of(), null);
        meanwhile.run();
        if (refuses) throw new WorkSourceException("TEST-refused", true);
        if (omits) return new WorkPage<>(List.of(), null);
        return new WorkPage<>(List.of(ListedIssue.known(ticket, Set.of(CONFIDENTIAL)).titled(
                new TicketTitle(WorkItemTitleFixture.RENAMED, WorkItemTitleFixture.CHANGED.plus(Duration.ofMinutes(5))))), null);
    }

    @Override public Set<Capability> capabilities() { throw new AssertionError(); }
    @Override public WorkPage<WorkIssueLocation> candidates(String cursor) { throw new AssertionError(); }
    @Override public WorkPage<LabelEvent> labelEvents(WorkIssueLocation issue, String cursor) { throw new AssertionError(); }
    @Override public String comment(WorkIssueLocation issue, String text, String effect) { throw new AssertionError(); }
    @Override public void transition(WorkIssueLocation issue, String transition, String effect) { throw new AssertionError(); }
}
