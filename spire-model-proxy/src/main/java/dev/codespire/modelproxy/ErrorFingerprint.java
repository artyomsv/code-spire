package dev.codespire.modelproxy;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Fingerprint only a complete, small bad-request message. Never log the body or a partial match. */
final class ErrorFingerprint {
    private static final int LIMIT = 4096;
    private static final String FIELD = "\"[a-z_]+\"\\s*+:\\s*+(?:null|\"[^\"\\\\]*+\")";
    // Accept only simple flat errors. Escapes, duplicate messages and nested values fail closed.
    private static final Pattern ENVELOPE = Pattern.compile(
            "\\{\\s*\"error\"\\s*:\\s*\\{\\s*((?:(?!\"message\")" + FIELD + "\\s*,\\s*){0,16})"
            + "\"message\"\\s*:\\s*\"([^\"\\\\]++)\""
            + "(?:\\s*,\\s*(?!\"message\")" + FIELD + "){0,16}\\s*}\\s*}");

    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    private boolean eligible;

    ErrorFingerprint(int status) {
        eligible = status == 400;
    }

    void accept(byte[] chunk, int length) {
        if (!eligible) return;
        eligible = length <= LIMIT - bytes.size();
        if (eligible) bytes.write(chunk, 0, length);
    }

    String suffix() {
        if (!eligible) return "";
        String body = bytes.toString(StandardCharsets.UTF_8).strip();
        Matcher envelope = ENVELOPE.matcher(body);
        String message = envelope.matches() ? envelope.group(2).strip() : body;
        if (message.isEmpty() || message.startsWith("{")) return "";
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return " error=" + HexFormat.of().formatHex(digest.digest(message.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            return "";
        }
    }
}
