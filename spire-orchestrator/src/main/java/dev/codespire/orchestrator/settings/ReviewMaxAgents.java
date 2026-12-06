package dev.codespire.orchestrator.settings;

import dev.codespire.contract.review.ReviewAgents;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * Max repository agents per review (Settings → General): how many repository agents one review runs at most, 0 to
 * 16; the four built-in agents are not counted (review agents, spec §1 and §9). No row means
 * {@link ReviewAgents#DEFAULT_MAX_REPO_AGENTS}.
 *
 * <p>Read fresh for every review command, so a change applies to the next review without a restart. A failed read and
 * an invalid stored value both read as the default four, increment 1's fixed cap, with a WARN: never a lift, and never
 * zero, which would silently drop every agent.
 */
@ApplicationScoped
public class ReviewMaxAgents {

    private static final Logger LOG = Logger.getLogger(ReviewMaxAgents.class);

    /** {@code app_setting} key. No row means the default. */
    public static final String KEY = "review.max-agents";

    @Inject
    AppSettingRepository settings;

    /**
     * What the settings screen shows: the stored cap, or null when unset or invalid; {@code invalidStoredValue} tells
     * an invalid row from no row, so a blank Save can clear it.
     */
    public record Shown(Integer maxAgents, boolean invalidStoredValue) {
    }

    /** The cap a review runs with: the stored value, or four when none is stored, it cannot be read or is invalid. */
    public int current() {
        Optional<String> stored;
        try {
            stored = settings.getStrictly(KEY);
        } catch (AppSettingRepository.ReadFailed e) {
            LOG.warnf(e.getCause(), "app_setting %s could not be read; this review runs at most %d repository agents",
                    KEY, ReviewAgents.DEFAULT_MAX_REPO_AGENTS);
            return ReviewAgents.DEFAULT_MAX_REPO_AGENTS;
        }
        if (stored.isEmpty()) {
            return ReviewAgents.DEFAULT_MAX_REPO_AGENTS;
        }
        Integer parsed = parse(stored.orElseThrow());
        if (parsed == null) {
            LOG.warnf("app_setting %s holds '%s', which is not a whole number from 0 to %d; reviews run at most %d "
                    + "repository agents until it is saved again in Settings -> General",
                    KEY, ReviewDiffLimit.excerpt(stored.orElseThrow()), ReviewAgents.MAX_REPO_AGENTS_LIMIT,
                    ReviewAgents.DEFAULT_MAX_REPO_AGENTS);
            return ReviewAgents.DEFAULT_MAX_REPO_AGENTS;
        }
        return parsed;
    }

    /** The cap for the settings screen. A read failure shows as unset; an invalid row is flagged as such. */
    public Shown shown() {
        Optional<String> stored = settings.get(KEY);
        Integer parsed = stored.map(ReviewMaxAgents::parse).orElse(null);
        return new Shown(parsed, stored.isPresent() && parsed == null);
    }

    /** Stores the cap, or clears it with {@code null}. Validate with {@link #isAccepted} first. */
    public void set(Integer maxAgents) {
        if (maxAgents == null) {
            settings.delete(KEY);
            return;
        }
        if (!isAccepted(BigDecimal.valueOf(maxAgents))) {
            throw new IllegalArgumentException("Max repository agents must be a whole number from 0 to "
                    + ReviewAgents.MAX_REPO_AGENTS_LIMIT + ", got " + maxAgents);
        }
        settings.set(KEY, Integer.toString(maxAgents));
    }

    /** True for a whole number from 0 to 16. */
    public static boolean isAccepted(BigDecimal value) {
        if (value.signum() != 0 && value.stripTrailingZeros().scale() > 0) {
            return false;
        }
        return value.compareTo(BigDecimal.ZERO) >= 0
                && value.compareTo(BigDecimal.valueOf(ReviewAgents.MAX_REPO_AGENTS_LIMIT)) <= 0;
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
