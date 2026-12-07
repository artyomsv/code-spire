package dev.codespire.revieweval;

import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.TokenType;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The run's table for the job summary and the log: one row per replayed head (its calls, tokens and cost, and how many
 * findings it recorded), then the totals and why the run stopped, if it did.
 */
final class RunSummary {

    private static final Set<TokenType> INPUT = Set.of(TokenType.INPUT, TokenType.CACHED_INPUT, TokenType.CACHE_WRITE);
    private static final Set<TokenType> OUTPUT = Set.of(TokenType.OUTPUT, TokenType.REASONING);

    /** One head: its name, what happened, its calls, and the findings written (null when nothing was written). */
    record Row(String head, String outcome, List<MeteredCalls.CallRecord> calls, Integer findings) {
    }

    private final List<Row> rows = new ArrayList<>();
    private final String settings;
    private String stopped;

    RunSummary(String settings) {
        this.settings = settings;
    }

    void add(Row row) {
        rows.add(row);
    }

    /** Marks the run as stopped early, for the reason given. */
    void stop(String reason) {
        stopped = reason;
    }

    boolean anyFailed() {
        return rows.stream().anyMatch(row -> !row.outcome().equals("written"));
    }

    String markdown(SpendCap cap) {
        StringBuilder out = new StringBuilder("## API replay\n\n").append(settings).append("\n\n")
                .append("| head | outcome | calls | input tokens | output tokens | cost | findings |\n")
                .append("|---|---|---|---|---|---|---|\n");
        List<MeteredCalls.CallRecord> all = new ArrayList<>();
        for (Row row : rows) {
            all.addAll(row.calls());
            out.append(line(row));
        }
        out.append(line(new Row("**all**", rows.size() + " heads", all, null)));
        out.append("\nSpent ").append(Money.usd(cap.spentMillicents())).append(" of the ")
                .append(Money.usd(cap.capMillicents())).append(" cap");
        if (cap.costUnknown()) {
            out.append(" (a call's cost is unknown, so the true spend may be higher)");
        }
        out.append(".\n");
        if (stopped != null) {
            out.append("\n**Stopped early:** ").append(stopped).append(". The heads not listed were not replayed.\n");
        }
        return out.toString();
    }

    /** One table line; a row that wrote no file leaves the findings cell empty. */
    private static String line(Row row) {
        List<MeteredCalls.CallRecord> calls = row.calls();
        return "| " + row.head() + " | " + row.outcome() + " | " + calls.size() + " | " + tokens(calls, INPUT) + " | "
                + tokens(calls, OUTPUT) + " | " + Money.usdOrUnknown(ReplayOutput.totalCost(calls)) + " | "
                + (row.findings() == null ? "" : row.findings()) + " |\n";
    }

    static long tokens(List<MeteredCalls.CallRecord> calls, Set<TokenType> types) {
        long total = 0;
        for (MeteredCalls.CallRecord record : calls) {
            ModelUsage usage = record.usage();
            if (usage != null) {
                total += types.stream().mapToLong(usage::tokensOf).sum();
            }
        }
        return total;
    }
}
