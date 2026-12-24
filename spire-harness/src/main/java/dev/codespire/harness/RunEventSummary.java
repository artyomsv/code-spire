package dev.codespire.harness;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** What the adapter saw across a whole run, handed back for classification and usage extraction. */
public record RunEventSummary(List<RunEvent> events, boolean sawAnyOutput) {

    public RunEventSummary {
        events = List.copyOf(Objects.requireNonNull(events, "events"));
    }

    public static RunEventSummary of(List<RunEvent> events) {
        return new RunEventSummary(events, events.stream().anyMatch(e -> e instanceof RunEvent.Output));
    }

    /** The last failure the harness reported, whole, or empty when it reported none. */
    public Optional<ReportedFailure> reported() {
        for (RunEvent event : events.reversed()) {
            if (event instanceof RunEvent.Reported report) {
                return Optional.of(report.failure());
            }
        }
        return Optional.empty();
    }
}
