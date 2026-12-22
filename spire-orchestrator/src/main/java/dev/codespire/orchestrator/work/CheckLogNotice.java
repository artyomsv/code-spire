package dev.codespire.orchestrator.work;

import java.util.List;
import java.util.Objects;

/**
 * Some logs of a head's failed checks are longer than the CI log limit, so a check repair read only their ends
 * (artyomsv/code-spire#663).
 *
 * @param limitKib the limit they were read with
 * @param logs how many logs were read
 * @param oversized how many of them are longer than the limit
 * @param largestBytes the largest one's real size, or null when a log is longer than one read takes and its host gave no
 *                     size
 */
public record CheckLogNotice(String head, int limitKib, int logs, int oversized, Long largestBytes) {

    /** One log: its real size, null when unknown, and whether it is longer than the limit. */
    record Size(Long bytes, boolean oversized) {}

    /** Null when every log fits. */
    static CheckLogNotice of(String head, int limitKib, List<Size> logs) {
        List<Size> over = logs.stream().filter(Size::oversized).toList();
        if (over.isEmpty()) return null;
        boolean known = over.stream().map(Size::bytes).allMatch(Objects::nonNull);
        return new CheckLogNotice(head, limitKib, logs.size(), over.size(),
                known ? (Long) over.stream().mapToLong(Size::bytes).max().orElseThrow() : null);
    }
}
