package dev.codespire.runworker;

import dev.codespire.contract.event.RunCredentialObserved;

import java.util.List;

/** Writes what the launcher told it, in order, into the caller's list: "created", "released" and "credential". */
final class RecordingRunObserver extends NoOpRunObserver {

    private final List<String> calls;

    RecordingRunObserver(List<String> calls) {
        this.calls = calls;
    }

    @Override
    public void unitCreated(String unitId, RunNotes notes) {
        calls.add("created");
    }

    @Override
    public void unitReleased() {
        calls.add("released");
    }

    @Override
    public void credentialObserved(RunCredentialObserved observation) {
        calls.add("credential");
    }
}
