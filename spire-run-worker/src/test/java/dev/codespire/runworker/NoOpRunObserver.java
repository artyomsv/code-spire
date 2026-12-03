package dev.codespire.runworker;

import dev.codespire.contract.event.RunEventRecord;
import dev.codespire.contract.event.RunCredentialObserved;

/** An observer for a test that ignores everything; a test subclass overrides only what it records. */
class NoOpRunObserver implements RunObserver {

    @Override
    public void event(RunEventRecord record) {
        // nothing
    }

    @Override
    public void unitCreated(String unitId, RunNotes notes) {
        // nothing
    }

    @Override
    public void unitReleased() {
        // nothing
    }

    @Override
    public void credentialObserved(RunCredentialObserved observed) {
        // nothing
    }
}
