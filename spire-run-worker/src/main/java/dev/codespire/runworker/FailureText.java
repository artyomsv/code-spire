package dev.codespire.runworker;

import dev.codespire.secrets.SecretScrub;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Makes a vendor's or a harness's own words safe to store and to show: no control character, no credential of the run, and
 * nothing in the shape of another credential or of an email address. The run's scrub knows only the secrets it was given,
 * and a vendor quotes what it likes: the account's address, a signed link, a key of another project.
 *
 * <p>The run's own credentials go first, while the text is still as it came. The patterns are best effort: they look for
 * well-known shapes, and they keep what a person needs to read, the words around a value and the address without its query.
 * Every repetition is bounded or possessive, because a harness line can be 64 KiB of text the agent chose.
 */
final class FailureText {

    /** The first group of every shape is what is kept in front of the marker. */
    private static final String KEPT = "$1" + Matcher.quoteReplacement(SecretScrub.REDACTED);

    private static final String SECRET =
            "(?:secret|token|api[_-]?key|access[_-]?key|private[_-]?key|credential|cookie|signature)";

    private static final String VALUE = "[^\\s\"',;&]";

    private static final List<Pattern> SHAPES = List.of(
            // A name and a password in an address.
            shape("([a-z][a-z0-9+.-]{1,15}://)[^\\s/?#@]{1,500}@"),
            // The query and the fragment of an address: a signature or a token travels there.
            shape("(https?://[^\\s?#]{1,2000}+[?#])[^\\s\"'<>)]++"),
            shape("(\\bauthorization[\"']?\\s{0,3}[:=]).*"),
            shape("(\\b(?:bearer|basic)\\s{1,3})(?=\\S{0,200}\\d)[\\w.+/=~-]{8,}+"),
            shape("((?:password|passwd)[\"']?\\s{0,3}[:=]\\s{0,3}[\"']?)" + VALUE + "++"),
            shape("(" + SECRET + "[\"']?\\s{0,3}=\\s{0,3}[\"']?)" + VALUE + "++"),
            // After a colon a value needs a digit: "invalid_api_key: The key was refused" is a sentence.
            shape("(" + SECRET + "[\"']?\\s{0,3}:\\s{0,3}[\"']?)(?=" + VALUE + "{0,200}\\d)" + VALUE + "{6,}+"),
            // Keys and tokens by the prefix their vendor gives them.
            shape("(\\b)(?:gh[a-z]_|github_pat_|glpat-|sk-|xox[a-z]-|AKIA|eyJ)[\\w.+/=-]{8,}+"),
            // Anything else as long as a token, with a digit in it. A UUID and a request id are shorter.
            shape("((?<![\\w+=-]))(?=[\\w+=-]{0,300}\\d)[\\w+=-]{40,}+"),
            shape("((?<![^\\s@<>()\"',;:=/]))[^\\s@<>()\"',;:=/]{1,64}+@(?:[\\w\\p{L}-]{1,63}+\\.){1,8}\\p{L}{2,63}"));

    private FailureText() {
    }

    private static Pattern shape(String regex) {
        return Pattern.compile("(?i)" + regex);
    }

    static String clean(SecretScrub runs, String text) {
        String clean = runs.clean(ControlCharacters.strip(text));
        for (Pattern shape : SHAPES) {
            clean = shape.matcher(clean).replaceAll(KEPT);
        }
        return clean;
    }
}
