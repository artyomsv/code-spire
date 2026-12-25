package dev.codespire.worksource.github;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** How a Link header is cut into its values, and when two API roots in it name the same path. */
final class GitHubPageLinks {
    private GitHubPageLinks() {}

    /** Two raw API roots name the same path once both are ASCII and their unreserved escapes are decoded. */
    static boolean sameRoot(String linked, String configured) {
        return normalizeUnreserved(asciiPath(linked)).equals(normalizeUnreserved(asciiPath(configured)));
    }

    /** Percent-encodes every non-ASCII character as its UTF-8 bytes, as URI.toASCIIString does; ASCII stays as it is. */
    static String asciiPath(String raw) {
        StringBuilder out = new StringBuilder(raw.length());
        raw.codePoints().forEach(codePoint -> {
            if (codePoint < 128) { out.append((char) codePoint); return; }
            for (byte b : new String(Character.toChars(codePoint)).getBytes(StandardCharsets.UTF_8))
                out.append('%').append(String.format(Locale.ROOT, "%02X", b & 0xFF));
        });
        return out.toString();
    }

    /** Decodes percent-encoded unreserved characters and upper-cases the hex digits of every other escape. */
    static String normalizeUnreserved(String raw) {
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '%' && i + 2 < raw.length()
                    && Character.digit(raw.charAt(i + 1), 16) >= 0 && Character.digit(raw.charAt(i + 2), 16) >= 0) {
                char decoded = (char) Integer.parseInt(raw.substring(i + 1, i + 3), 16);
                if (Character.isLetterOrDigit(decoded) && decoded < 128 || "-._~".indexOf(decoded) >= 0) out.append(decoded);
                else out.append('%').append(raw.substring(i + 1, i + 3).toUpperCase(Locale.ROOT));
                i += 2;
            } else out.append(c);
        }
        return out.toString();
    }

    /** Splits a Link header at the commas between its values, never inside a URI or a quoted parameter. */
    static List<String> linkValues(String header) {
        List<String> values = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inUri = false;
        boolean inQuotes = false;
        for (int i = 0; i < header.length(); i++) {
            char c = header.charAt(i);
            if (inQuotes) { if (c == '"') inQuotes = false; }
            else if (inUri) { if (c == '>') inUri = false; }
            else if (c == '<') inUri = true;
            else if (c == '"') inQuotes = true;
            else if (c == ',') { values.add(current.toString()); current.setLength(0); continue; }
            current.append(c);
        }
        values.add(current.toString());
        return values;
    }
}
