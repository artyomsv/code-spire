package dev.codespire.orchestrator.settings;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * The CI log limit (Settings → General): how many KiB from the end of a failed job's log a check repair reads
 * (artyomsv/code-spire#663). No row means {@link #DEFAULT_KIB}.
 *
 * <p>Read fresh for every repair, so a change applies to the next Recheck without a restart. A failed read and an invalid
 * stored value both read as the default, with a WARN.
 */
@ApplicationScoped
public class CheckLogLimit {

    private static final Logger LOG = Logger.getLogger(CheckLogLimit.class);

    /** {@code app_setting} key. No row means the default. */
    public static final String KEY = "factory.check-log-limit-kib";

    public static final int DEFAULT_KIB = 256;

    /** What the reader took before the setting existed. */
    public static final int MIN_KIB = 16;

    /** Twelve logs are held and searched at once inside one 20-second budget. */
    public static final int MAX_KIB = 4096;

    @Inject
    AppSettingRepository settings;

    /** The stored limit, or null when unset or invalid; {@code invalidStoredValue} tells the two apart. */
    public record Shown(Integer limitKib, boolean invalidStoredValue) {
    }

    /** The limit a repair reads with. */
    public int current() {
        Optional<String> stored;
        try {
            stored = settings.getStrictly(KEY);
        } catch (AppSettingRepository.ReadFailed e) {
            LOG.warnf(e.getCause(), "app_setting %s could not be read; this repair reads %d KiB of each log", KEY, DEFAULT_KIB);
            return DEFAULT_KIB;
        }
        if (stored.isEmpty()) {
            return DEFAULT_KIB;
        }
        Integer parsed = parse(stored.orElseThrow());
        if (parsed == null) {
            LOG.warnf("app_setting %s holds '%s', which is not a whole number from %d to %d; repairs read %d KiB of each log "
                    + "until it is saved again in Settings -> General", KEY, ReviewDiffLimit.excerpt(stored.orElseThrow()),
                    MIN_KIB, MAX_KIB, DEFAULT_KIB);
            return DEFAULT_KIB;
        }
        return parsed;
    }

    /** The limit for the settings screen. A read failure shows as unset; an invalid row is flagged as such. */
    public Shown shown() {
        Optional<String> stored = settings.get(KEY);
        Integer parsed = stored.map(CheckLogLimit::parse).orElse(null);
        return new Shown(parsed, stored.isPresent() && parsed == null);
    }

    /** Stores the limit, or clears it with {@code null}. Validate with {@link #isAccepted} first. */
    public void set(Integer kib) {
        if (kib == null) {
            settings.delete(KEY);
            return;
        }
        if (!isAccepted(BigDecimal.valueOf(kib))) {
            throw new IllegalArgumentException("CI log limit must be a whole number from " + MIN_KIB + " to " + MAX_KIB + ", got " + kib);
        }
        settings.set(KEY, Integer.toString(kib));
    }

    public static boolean isAccepted(BigDecimal value) {
        return value.stripTrailingZeros().scale() <= 0 && value.compareTo(BigDecimal.valueOf(MIN_KIB)) >= 0
                && value.compareTo(BigDecimal.valueOf(MAX_KIB)) <= 0;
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
