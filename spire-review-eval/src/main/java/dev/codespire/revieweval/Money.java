package dev.codespire.revieweval;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Millicents shown as US dollars, the way the summary table and the log print them. */
final class Money {

    private Money() {
    }

    /** {@code $1.2346} for 123,456 millicents: four decimals, so a small call does not read as free. */
    static String usd(long millicents) {
        return "$" + BigDecimal.valueOf(millicents)
                .divide(BigDecimal.valueOf(EvalOptions.MILLICENTS_PER_USD), 4, RoundingMode.HALF_UP).toPlainString();
    }

    /** As {@link #usd(long)}; "unknown" when a cost could not be established. */
    static String usdOrUnknown(Long millicents) {
        return millicents == null ? "unknown" : usd(millicents.longValue());
    }
}
