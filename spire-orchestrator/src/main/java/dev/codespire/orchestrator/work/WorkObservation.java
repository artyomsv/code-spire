package dev.codespire.orchestrator.work;

import dev.codespire.worksource.WorkSource;

/** Only label evidence can reach admission or recovery, even if completion is blocked. */
sealed interface WorkObservation permits WorkEvidence, WorkObservation.Closed {
    WorkEvidence.Reading reading();

    record Closed(WorkSource.Fetch.Found fetch, WorkEvidence.Reading reading) implements WorkObservation {}
}
