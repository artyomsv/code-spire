package dev.codespire.secrets;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Removes from a vendor's words what looks like a credential or an email address. {@link SecretScrub} knows only the secrets
 * it was given, and a vendor quotes what it likes: the account's address, a signed link, a key of another project.
 *
 * <p>The patterns are best effort: they look for well-known shapes, and they keep what a person needs to read, the words
 * around a value and the address without its query. {@link SecretScrub#cleanDiagnosticLine} is the stricter choice for output
 * that nobody has to read as a sentence. Every repetition is bounded or possessive, because a line can be 64 KiB of text an
 * agent chose.
 *
 * <p>The prefixes of the vendors' tokens are here and not in a service, because core code names no vendor.
 */
public final class SecretShapes {

    /** The first group of every shape is what is kept in front of the marker. */
    private static final String KEPT = "$1" + Matcher.quoteReplacement(SecretScrub.REDACTED);

    private static final String SECRET =
            "(?:secret|token|api[_-]?key|access[_-]?key|private[_-]?key|credential|cookie|signature)";

    private static final String VALUE = "[^\\s\"',;&]";

    /** A whole value with no quote around it; an escaped quote belongs to the quoted rule. */
    private static final String UNQUOTED = "(?!\\\\[\"'])" + VALUE + "++";

    /** Between a name and its value; the name can end in a quote, which a JSON text inside a JSON text escapes. */
    private static final String NAME_END = "\\\\?[\"']?\\s{0,3}";

    /** The rest of a quoted value: up to the quote that opened it (group 2), or to the end when a cut took that quote. */
    private static final String QUOTED = "(?:\\\\{3}[\"']|(?!\\2)(?:\\\\[\\s\\S]|[^\\\\]))++";

    /** The marks that end the sentence around an address. Bounded, because it is asked at every character. */
    private static final String SENTENCE_END = "[)'.,;:!?\\]}*]{0,4}+(?:[\\s\"<>]|\\z)";

    private static final List<Pattern> SHAPES = List.of(
            // A name and a password in an address.
            shape("([a-z][a-z0-9+.-]{1,15}://)[^\\s/?#@]{1,500}@"),
            // The query and the fragment of an address: a signature or a token travels there.
            shape("(https?://[^\\s?#]{1,2000}+[?#])(?:(?!" + SENTENCE_END + ")[^\\s\"<>])++"),
            shape("(\\bauthorization" + NAME_END + "[:=]).*"),
            // A bearer value can be letters only. "Bearer authentication is required" is a sentence.
            shape("(\\bbearer\\s{1,3}[\"']?)(?!(?:authentication|authorization|credentials?)\\b)[\\w.+/=~-]{8,}+"),
            // "Basic" starts many sentences, so its value needs a digit or the mixed case of Base64.
            shape("(\\bbasic\\s{1,3}[\"']?)(?=[\\w.+/=~-]{0,200}(?:\\d|(?-i:[a-z][A-Z])))[\\w.+/=~-]{8,}+"),
            // A quoted value goes whole, before the rules below, which end at the first space or separator.
            shape("((?:password|passwd|" + SECRET + ")" + NAME_END + "[:=]\\s{0,3}(\\\\?[\"']))" + QUOTED),
            // A cookie header holds several pairs.
            shape("(\\bcookie\\s{0,3}:\\s{0,3})(?=[^\\s\"'=;]{1,100}=).*"),
            shape("((?:password|passwd)" + NAME_END + "[:=]\\s{0,3})" + UNQUOTED),
            shape("(" + SECRET + NAME_END + "=\\s{0,3})" + UNQUOTED),
            // After a colon a value needs a digit: "invalid_api_key: The key was refused" is a sentence.
            shape("(" + SECRET + NAME_END + ":\\s{0,3})(?=" + VALUE + "{0,200}\\d)" + VALUE + "{6,}+"),
            // Keys and tokens by the prefix their vendor gives them.
            shape("(\\b)(?:gh[a-z]_|github_pat_|glpat-|sk-|xox[a-z]-|AKIA|eyJ)[\\w.+/=-]{8,}+"),
            // Anything else as long as a token, with a digit in it. A UUID and a request id are shorter.
            shape("((?<![\\w+=-]))(?=[\\w+=-]{0,300}\\d)[\\w+=-]{40,}+"),
            shape("((?<![^\\s@<>()\"',;:=/]))[^\\s@<>()\"',;:=/]{1,64}+@(?:[\\w\\p{L}-]{1,63}+\\.){1,8}\\p{L}{2,63}"));

    private SecretShapes() {
    }

    private static Pattern shape(String regex) {
        return Pattern.compile("(?i)" + regex);
    }

    /** The text with every value of a known shape replaced. Remove control characters and the known secrets first. */
    public static String clean(String text) {
        String clean = text;
        for (Pattern shape : SHAPES) {
            clean = shape.matcher(clean).replaceAll(KEPT);
        }
        return clean;
    }
}
