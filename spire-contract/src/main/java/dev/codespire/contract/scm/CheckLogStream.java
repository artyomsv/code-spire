package dev.codespire.contract.scm;

import java.util.Objects;
import java.util.OptionalLong;

/** A forward read of one untrusted job log. None of these types are persisted. */
public final class CheckLogStream {
    public static final int CHUNK_BYTES = 8192;

    private CheckLogStream() {}

    public record Request(RepoRef repo, CheckRun check, int maxBytes) {
        public Request {
            Objects.requireNonNull(repo);
            Objects.requireNonNull(check);
            if (maxBytes <= 0) throw new IllegalArgumentException("Expected a positive log budget");
        }
    }

    public enum Stop { EOF, SIZE, TIME, UNAVAILABLE }

    /**
     * Supply a fresh instance per attempt. Callbacks are serialized and must be bounded and nonblocking.
     * Consume only [0, length) of the borrowed buffer (at most CHUNK_BYTES) before returning.
     * Keep only safe derived state. Only EOF confirms a final unterminated line. A retry can discard
     * the entire attempt, so publish only the value selected by the returned Result.
     */
    public interface Attempt<T> {
        void accept(byte[] buffer, int length);
        T finish(Stop stop);
    }

    /** Total is measured at EOF or trusted from response metadata. Value is absent before any body. */
    public record Result<T>(Stop stop, OptionalLong totalBytes, T value) {
        public static <T> Result<T> unavailable() {
            return new Result<>(Stop.UNAVAILABLE, OptionalLong.empty(), null);
        }
    }
}
