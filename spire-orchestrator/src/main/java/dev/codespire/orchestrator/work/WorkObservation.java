package dev.codespire.orchestrator.work;

import dev.codespire.worksource.WorkSource;

/** Only label evidence can reach admission or recovery, even if completion is blocked. */
sealed interface WorkObservation permits WorkEvidence, WorkObservation.Closed, WorkObservation.Current {
    WorkEvidence.Reading reading();

    /** A single open read can refresh the display, but cannot authorize label decisions. */
    record Current(WorkSource.Fetch.Found fetch, WorkEvidence.Reading reading) implements WorkObservation {}

    record Closed(WorkSource.Fetch.Found fetch, WorkEvidence.Reading reading) implements WorkObservation {}
}
