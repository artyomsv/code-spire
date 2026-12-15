package dev.codespire.runworker;

import dev.codespire.harness.HarnessAdapter;
import dev.codespire.harness.RunEvent;

import java.util.function.Consumer;

/**
 * Reads the agent's stdout, one line at a time: one parse, two readers. The fold decides the run's outcome and stays
 * bounded; the transcript is the operator-facing tier and is bounded separately. The fold also keeps the harness's
 * last final message, which a reply run with no answer file falls back to ({@link ReadOnlyResults}).
 */
final class AgentLines implements Consumer<String> {

    private final HarnessAdapter adapter;

    private final RunEventFold seen;

    private final RunEventStream transcript;

    AgentLines(HarnessAdapter adapter, RunEventFold seen, RunEventStream transcript) {
        this.adapter = adapter;
        this.seen = seen;
        this.transcript = transcript;
    }

    @Override
    public void accept(String line) {
        for (RunEvent event : adapter.parseAll(line)) {
            seen.accept(event);
            transcript.accept(event);
        }
        adapter.finalMessage(line).ifPresent(seen::noteFinalMessage);
    }
}
