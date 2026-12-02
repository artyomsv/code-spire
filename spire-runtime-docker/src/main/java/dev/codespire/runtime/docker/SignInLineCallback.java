package dev.codespire.runtime.docker;

import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.model.Frame;
import dev.codespire.runtime.TerminalText;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

/**
 * Turns the daemon's byte frames of a sign-in unit's log back into lines.
 *
 * <p>A frame is a chunk of the stream, not a line. The one-time code and the link can land split
 * across two of them, and a caller that showed half a code would send the operator to type half a
 * code — so a partial tail is held until its newline arrives.
 */
final class SignInLineCallback extends ResultCallback.Adapter<Frame> {

    private final Consumer<String> lines;
    private final StringBuilder pending = new StringBuilder();

    SignInLineCallback(Consumer<String> lines) {
        this.lines = lines;
    }

    @Override
    public void onNext(Frame frame) {
        pending.append(new String(frame.getPayload(), StandardCharsets.UTF_8));
        int newline;
        while ((newline = pending.indexOf("\n")) >= 0) {
            String line = pending.substring(0, newline);
            pending.delete(0, newline + 1);
            emit(line);
        }
    }

    @Override
    public void onComplete() {
        // Whatever the unit printed without a trailing newline is still something it said.
        emit(pending.toString());
        pending.setLength(0);
        super.onComplete();
    }

    /** Terminal codes are removed before a line leaves this class ({@link TerminalText}). */
    private void emit(String line) {
        String plain = TerminalText.strip(line);
        if (!plain.isBlank()) lines.accept(plain);
    }
}
