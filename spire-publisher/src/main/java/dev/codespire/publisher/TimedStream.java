package dev.codespire.publisher;

import dev.codespire.workspace.TimeLimit;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;

/** A stream that ends with the exception of its time limit, so work on a large file stops with it. */
final class TimedStream extends FilterInputStream {

    private final TimeLimit time;

    TimedStream(InputStream in, TimeLimit time) {
        super(in);
        this.time = time;
    }

    @Override
    public int read() throws IOException {
        time.check();
        return super.read();
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        time.check();
        return super.read(buffer, offset, length);
    }
}
