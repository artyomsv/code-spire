package dev.codespire.harness;

import java.util.Objects;

/**
 * What the harness itself said about its failure, in parts: the code and the message as the vendor wrote them, and the
 * harness's name for the session. A part it did not say is the empty text. All of it is untrusted and not yet scrubbed: the
 * run worker removes the credentials and bounds each part before it leaves the worker (artyomsv/code-spire#626).
 *
 * <p>The outcome's detail joins the same facts into one line for a log. A screen reads the parts and never that line.
 */
public record ReportedFailure(String code, String message, String sessionId) {

    public static final ReportedFailure NONE = new ReportedFailure("", "", "");

    public ReportedFailure {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(message, "message");
        Objects.requireNonNull(sessionId, "sessionId");
    }
}
