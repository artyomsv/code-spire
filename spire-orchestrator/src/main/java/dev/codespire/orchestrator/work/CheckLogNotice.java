package dev.codespire.orchestrator.work;

import dev.codespire.contract.scm.CheckLogStream;
import java.util.List;
import java.util.Objects;

/**
 * How the logs of a head's failed checks compare with the CI log limit.
 *
 * @param limitKib the limit they were read with
 * @param logs how many logs were fetched
 * @param oversized how many of them are longer than the limit; 0 when every log fits
 * @param largestBytes the largest oversized one's real size, or null when there is none, or when any oversized log has unknown size
 */
public record CheckLogNotice(String head, int limitKib, int logs, int oversized, Long largestBytes) {

    /** One log: its real size, null when unknown, and whether it is longer than the limit. */
    record Size(Long bytes, boolean oversized) {
        static Size of(CheckLogStream.Result<?> result) {
            return new Size(result.totalBytes().isPresent() ? result.totalBytes().getAsLong() : null,
                    result.stop() == CheckLogStream.Stop.SIZE);
        }
    }

    /** Null when no log was fetched. */
    static CheckLogNotice of(String head, int limitKib, List<Size> logs) {
        if (logs.isEmpty()) return null;
        List<Long> over = logs.stream().filter(Size::oversized).map(Size::bytes).toList();
        boolean known = !over.isEmpty() && over.stream().allMatch(Objects::nonNull);
        return new CheckLogNotice(head, limitKib, logs.size(), over.size(), known ? over.stream().max(Long::compare).orElseThrow() : null);
    }
}
