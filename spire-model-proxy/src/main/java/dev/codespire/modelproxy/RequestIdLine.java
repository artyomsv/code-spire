package dev.codespire.modelproxy;

import java.io.PrintStream;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The id the vendor gave one answer, written as one line: {@code spire-request <route> <status> id=<id>}. A vendor's
 * support finds a call by it, and an error that arrives inside a 200 stream reaches the agent without it.
 *
 * <p>Read from the first of {@link #HEADERS} the answer carries, first value only. Nothing is written when it is not
 * {@code [A-Za-z0-9_-]{1,128}} or when the credential or the account id appears in it. No body is read.
 */
final class RequestIdLine {

    private static final List<String> HEADERS = List.of("x-request-id", "openai-request-id", "request-id");

    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,128}");

    private final PrintStream log;
    private final Credential credential;

    RequestIdLine(PrintStream log, Credential credential) {
        this.log = log;
        this.credential = credential;
    }

    /** Writes the line for one answer, or nothing; {@code route} is {@link RequestLine#route()}. */
    void record(String route, int status, Map<String, List<String>> headers) {
        String id = idIn(headers);
        if (!ID.matcher(id).matches() || credential.appearsIn(id)) {
            return;
        }
        log.println("spire-request " + route + " " + status + " id=" + id);
        log.flush();
    }

    private static String idIn(Map<String, List<String>> headers) {
        for (String wanted : HEADERS) {
            for (Map.Entry<String, List<String>> header : headers.entrySet()) {
                if (header.getKey() != null && wanted.equals(header.getKey().toLowerCase(Locale.ROOT))
                        && !header.getValue().isEmpty()) {
                    return header.getValue().getFirst();
                }
            }
        }
        return "";
    }
}
