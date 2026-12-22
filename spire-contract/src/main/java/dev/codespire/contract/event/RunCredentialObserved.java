package dev.codespire.contract.event;

import dev.codespire.contract.work.HarnessPayer;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;

/**
 * What a run's model proxy last read of its credential's vendor limits: numbers only, no source and no secret. It
 * is neither a run's outcome nor a charge; the orchestrator keeps it on the credential's pool member.
 */
public record RunCredentialObserved(String runId, Instant observedAt, Map<String, Double> numbers)
        implements RunResult {

    public RunCredentialObserved {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(observedAt, "observedAt");
        numbers = Map.copyOf(Objects.requireNonNull(numbers, "numbers"));
        if (numbers.size() > 16) throw new IllegalArgumentException("A limit report holds at most 16 numbers");
        for (Map.Entry<String, Double> number : numbers.entrySet()) {
            if (!number.getKey().matches("[a-z0-9-]{1,64}"))
                throw new IllegalArgumentException("A limit number's name is lower-case letters, digits and dashes");
            double value = number.getValue();
            if (!Double.isFinite(value) || value < 0)
                throw new IllegalArgumentException("A limit number is finite and not negative");
        }
    }

    /** Never charged, so it names nobody. */
    @Override
    public RunCredentialObserved withPayer(HarnessPayer member) {
        return this;
    }
}
