package dev.codespire.revieweval;

import dev.codespire.contract.review.ReviewDepth;
import dev.codespire.llm.LangChain4jLlmProvider;

import java.math.BigDecimal;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * What one API replay does, read from the environment the workflow sets. Nothing comes from the command line, so a
 * workflow input is never parsed by a shell. The API key is not part of this record: a record prints every component,
 * and the key is read once, where the credential is built ({@link ReviewEvalMain}).
 *
 * @param tag           the folder under {@code tools/review-eval/runs/}
 * @param depth         Economy, Standard or Thorough (review agents, spec §2)
 * @param verify        whether the 7c verify call runs after the review
 * @param reasoningEffort {@code low}, {@code medium} or {@code high} to send instead of the catalog entry's
 *                      {@code api.reasoningEffort}, or null to send the catalog's; only a provider type that sends a
 *                      reasoning effort takes one ({@link #reasoningEffort(String, String)})
 * @param endpoint      the provider type, its base URL and the review model
 * @param capMillicents the spend cap; no call starts whose estimate would pass it
 * @param prs           the pull requests to replay; empty means every one in the set
 * @param paths         where the set, the pull requests' texts and any added agent files are
 */
public record EvalOptions(String tag, ReviewDepth depth, boolean verify, String reasoningEffort, Endpoint endpoint,
                          long capMillicents, Set<Long> prs, Paths paths) {

    /** The provider type ({@code openai}, {@code anthropic}, {@code gemini}), its base URL and the model name. */
    public record Endpoint(String type, String baseUrl, String model) {
    }

    /** The evaluation set, the folder of pull request texts ({@code <pr>.json}), and agent files to add, or null. */
    public record Paths(Path setDir, Path pullRequestDir, Path agentsDir) {
    }

    static final String PREFIX = "REVIEW_EVAL_";
    /** A folder name, never a path: no separator, no leading dot. */
    private static final Pattern TAG = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");
    /** Millicents in one US dollar: 100 cents of 1,000 millicents each. */
    static final long MILLICENTS_PER_USD = 100_000L;
    /** The highest cap accepted, so a mistyped "4000" is refused rather than spent. */
    static final BigDecimal MAX_CAP_USD = new BigDecimal("1000.00");
    /** The efforts the catalog validator allows for {@code api.reasoningEffort} ({@code CatalogValidator}). */
    static final Set<String> REASONING_EFFORTS = Set.of("low", "medium", "high");
    /** The reasoning effort setting that keeps the catalog entry's value. */
    static final String CATALOG_EFFORT = "catalog";

    public EvalOptions {
        prs = Set.copyOf(prs);
    }

    /** Reads and checks every value; a missing or malformed one is refused with its variable's name. */
    public static EvalOptions from(Map<String, String> env) {
        Endpoint endpoint = new Endpoint(required(env, "PROVIDER_TYPE").toLowerCase(Locale.ROOT),
                baseUrl(required(env, "BASE_URL")), required(env, "MODEL"));
        Paths paths = new Paths(Path.of(env.getOrDefault(PREFIX + "SET_DIR", "tools/review-eval/set")),
                Path.of(required(env, "PR_DIR")), optionalPath(env.get(PREFIX + "AGENTS_DIR")));
        return new EvalOptions(tag(required(env, "TAG")), depth(required(env, "DEPTH")),
                flag(env.getOrDefault(PREFIX + "VERIFY", "true")),
                reasoningEffort(env.getOrDefault(PREFIX + "REASONING_EFFORT", CATALOG_EFFORT), endpoint.type()),
                endpoint,
                capMillicents(env.getOrDefault(PREFIX + "SPEND_CAP_USD", "40.00")),
                prs(env.getOrDefault(PREFIX + "PRS", "")), paths);
    }

    /** The output folder of this tag under {@code runsRoot}. */
    public Path runsDir(Path runsRoot) {
        return runsRoot.resolve(tag);
    }

    static String tag(String value) {
        if (!TAG.matcher(value).matches()) {
            throw new IllegalArgumentException(PREFIX + "TAG must be letters, digits, '.', '_' or '-' (at most 64), "
                    + "starting with a letter or digit");
        }
        return value;
    }

    /**
     * The base URL the API key is sent to: https with a host, no user info, query or fragment; plain http only to the
     * local host, for a fake endpoint. Refused before any client is built.
     */
    static String baseUrl(String value) {
        URI uri;
        try {
            uri = new URI(value);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException(PREFIX + "BASE_URL is not a URL", e);
        }
        boolean local = "localhost".equals(uri.getHost()) || "127.0.0.1".equals(uri.getHost());
        boolean secure = "https".equals(uri.getScheme()) || ("http".equals(uri.getScheme()) && local);
        if (!secure || uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                || uri.getRawFragment() != null) {
            throw new IllegalArgumentException(PREFIX + "BASE_URL must be an https URL with a host and no user info,"
                    + " query or fragment (plain http only to localhost)");
        }
        return value;
    }

    static ReviewDepth depth(String value) {
        try {
            return ReviewDepth.valueOf(value.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(PREFIX + "DEPTH must be economy, standard or thorough", e);
        }
    }

    static boolean flag(String value) {
        return switch (value.strip().toLowerCase(Locale.ROOT)) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalArgumentException(PREFIX + "VERIFY must be true or false");
        };
    }

    /**
     * {@code catalog} or blank keeps the catalog entry's effort (null); {@code low}, {@code medium} or {@code high}
     * replaces it. Anything else is refused before anything is spent.
     */
    static String reasoningEffort(String value) {
        String effort = value.strip().toLowerCase(Locale.ROOT);
        if (effort.isEmpty() || effort.equals(CATALOG_EFFORT)) {
            return null;
        }
        if (!REASONING_EFFORTS.contains(effort)) {
            throw new IllegalArgumentException(PREFIX + "REASONING_EFFORT must be catalog, low, medium or high, not "
                    + value.strip());
        }
        return effort;
    }

    /**
     * As {@link #reasoningEffort(String)}, and an override is refused for a provider type that would not send it
     * ({@link LangChain4jLlmProvider#sendsReasoningEffort}): the native Anthropic and Gemini clients leave the effort
     * out, so the replay would pay for the provider's default while its files said otherwise.
     */
    static String reasoningEffort(String value, String providerType) {
        String effort = reasoningEffort(value);
        if (effort != null && !LangChain4jLlmProvider.sendsReasoningEffort(providerType)) {
            throw new IllegalArgumentException(PREFIX + "REASONING_EFFORT " + effort + " cannot be sent: a "
                    + providerType + " provider sends no reasoning effort (only "
                    + LangChain4jLlmProvider.OPENAI_COMPATIBLE_TYPE + " does); use catalog");
        }
        return effort;
    }

    /** US dollars with at most two decimals, above zero and at most {@link #MAX_CAP_USD}, as millicents. */
    static long capMillicents(String usd) {
        BigDecimal value;
        try {
            value = new BigDecimal(usd.strip());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(PREFIX + "SPEND_CAP_USD must be a number of US dollars, like 40.00", e);
        }
        if (value.signum() <= 0 || value.compareTo(MAX_CAP_USD) > 0 || value.stripTrailingZeros().scale() > 2) {
            throw new IllegalArgumentException(PREFIX + "SPEND_CAP_USD must be above 0 and at most " + MAX_CAP_USD
                    + ", in dollars and cents");
        }
        return value.multiply(BigDecimal.valueOf(MILLICENTS_PER_USD)).longValueExact();
    }

    /** Pull request numbers separated by spaces or commas; blank means every pull request in the set. */
    static Set<Long> prs(String list) {
        Set<Long> prs = new TreeSet<>();
        for (String part : list.strip().split("[\\s,]+")) {
            if (part.isEmpty()) {
                continue;
            }
            if (!part.matches("[1-9][0-9]{0,9}")) {
                throw new IllegalArgumentException(PREFIX + "PRS must be pull request numbers, not " + part);
            }
            prs.add(Long.parseLong(part));
        }
        return prs;
    }

    private static String required(Map<String, String> env, String name) {
        String value = env.get(PREFIX + name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(PREFIX + name + " is required");
        }
        return value.strip();
    }

    private static Path optionalPath(String value) {
        return value == null || value.isBlank() ? null : Path.of(value.strip());
    }

    /** For a log line: every value but the paths, none of them secret. */
    String describe() {
        return "tag " + tag + ", depth " + depth + ", verify " + verify + ", " + endpoint.type() + " model "
                + endpoint.model() + ", reasoning effort "
                + (reasoningEffort == null ? CATALOG_EFFORT : reasoningEffort) + ", cap " + Money.usd(capMillicents)
                + ", pull requests " + (prs.isEmpty() ? "all" : Arrays.toString(prs.toArray()));
    }
}
