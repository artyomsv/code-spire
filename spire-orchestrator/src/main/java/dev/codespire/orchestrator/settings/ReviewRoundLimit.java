package dev.codespire.orchestrator.settings;

import dev.codespire.contract.review.ReviewRound;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * The round limit (Settings → General, round-aware re-review slice 4): from this round the bot opens only a new Blocker,
 * or a new Major on a changed line, and counts the rest. One value for the deployment, 0 (never) or 2 to 20; no row means
 * {@link ReviewRound#DEFAULT_LIMIT}.
 *
 * <p>Read fresh for every round, so a change applies to the next review without a restart. A failed read and an
 * invalid stored value both read as the default, with a WARN: a limit that exists is the safe direction, since without
 * one nothing guarantees a review loop ends (spec §2).
 */
@ApplicationScoped
public class ReviewRoundLimit {

    private static final Logger LOG = Logger.getLogger(ReviewRoundLimit.class);

    /** {@code app_setting} key. No row means the default. */
    public static final String KEY = "review.round-limit";

    @Inject
    AppSettingRepository settings;

    /**
     * What the settings screen shows: the stored limit, or null when unset or invalid; {@code invalidStoredValue} tells
     * an invalid row from no row, so a blank Save can clear it.
     */
    public record Shown(Integer roundLimit, boolean invalidStoredValue) {
    }

    /** The limit a round is reviewed with: the stored value, or the default when none, unreadable or invalid. */
    public int current() {
        Optional<String> stored;
        try {
            stored = settings.getStrictly(KEY);
        } catch (AppSettingRepository.ReadFailed e) {
            LOG.warnf(e.getCause(), "app_setting %s could not be read; this round is reviewed with the round limit %d",
                    KEY, ReviewRound.DEFAULT_LIMIT);
            return ReviewRound.DEFAULT_LIMIT;
        }
        return stored.map(ReviewRoundLimit::ofStored).orElse(ReviewRound.DEFAULT_LIMIT);
    }

    /** The limit a stored value means: itself when valid, else the default with a WARN. */
    public static int ofStored(String stored) {
        Integer parsed = parse(stored);
        if (parsed == null) {
            LOG.warnf("app_setting %s holds '%s', which is not 0 or a round from 2 to 20; reviews use the round limit %d "
                    + "until it is saved again in Settings -> General", KEY, ReviewDiffLimit.excerpt(stored),
                    ReviewRound.DEFAULT_LIMIT);
            return ReviewRound.DEFAULT_LIMIT;
        }
        return parsed;
    }

    /** The limit for the settings screen. A read failure shows as unset; an invalid row is flagged as such. */
    public Shown shown() {
        Optional<String> stored = settings.get(KEY);
        Integer parsed = stored.map(ReviewRoundLimit::parse).orElse(null);
        return new Shown(parsed, stored.isPresent() && parsed == null);
    }

    /** Stores the limit, or clears it with {@code null}. Validate with {@link #isAccepted} first. */
    public void set(Integer roundLimit) {
        if (roundLimit == null) {
            settings.delete(KEY);
            return;
        }
        if (!isAccepted(BigDecimal.valueOf(roundLimit))) {
            throw new IllegalArgumentException("The round limit must be 0 or a round from 2 to 20, got " + roundLimit);
        }
        settings.set(KEY, Integer.toString(roundLimit));
    }

    /** True for 0, and for a whole number from 2 to 20. */
    public static boolean isAccepted(BigDecimal value) {
        if (value.signum() != 0 && value.stripTrailingZeros().scale() > 0) {
            return false;
        }
        try {
            return ReviewRound.isLimit(value.intValueExact());
        } catch (ArithmeticException tooLarge) {
            return false;
        }
    }

    private static Integer parse(String raw) {
        try {
            BigDecimal value = new BigDecimal(raw.strip());
            return isAccepted(value) ? value.intValueExact() : null;
        } catch (NumberFormatException | ArithmeticException e) {
            return null;
        }
    }
}
