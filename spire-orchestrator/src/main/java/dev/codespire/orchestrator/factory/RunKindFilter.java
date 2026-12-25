package dev.codespire.orchestrator.factory;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * The kinds the runs list is narrowed to. Several are asked for with a comma, so the review page can read the newest run of
 * a review's own kinds whatever number of replies came after it.
 */
final class RunKindFilter {

    private RunKindFilter() {
    }

    /**
     * The kinds {@link RunKind} names, joined by commas for {@code RunFilter}, or a 400 that names what is accepted.
     *
     * @param asked the query parameter; null matches every kind
     */
    static String of(String asked) {
        if (asked == null) {
            return null;
        }
        Set<String> kinds = new LinkedHashSet<>();
        for (String kind : asked.split(",", -1)) {
            try {
                kinds.add(RunKind.valueOf(kind.strip().toUpperCase(Locale.ROOT)).name());
            } catch (IllegalArgumentException notAKind) {
                throw DispatchRequestParser.badRequest("unknown run kind '" + kind.strip() + "'; one of "
                        + Arrays.toString(RunKind.values()));
            }
        }
        return String.join(",", kinds);
    }
}
