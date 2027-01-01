package dev.codespire.runtime.docker;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;

/**
 * Carries an archive from the thread that writes it to the thread that sends it to the daemon. The reader sees an end only
 * after {@link #finish()}. A pipe that is closed without it gives the reader an error, which breaks the request off.
 */
final class ArchivePipe implements AutoCloseable {
    private static final int BUFFER = 1 << 20;

    private final PipedInputStream reading = new PipedInputStream(BUFFER);
    private final PipedOutputStream writing;
    private volatile boolean isWhole;

    ArchivePipe() throws IOException {
        this.writing = new PipedOutputStream(reading);
    }

    OutputStream output() {
        return writing;
    }

    InputStream input() {
        return new FilterInputStream(reading) {
            @Override
            public int read() throws IOException {
                return checked(super.read());
            }

            @Override
            public int read(byte[] target, int offset, int length) throws IOException {
                return checked(super.read(target, offset, length));
            }
        };
    }

    private int checked(int read) throws IOException {
        if (read < 0 && !isWhole) {
            throw new IOException("the archive broke off");
        }
        return read;
    }

    void finish() throws IOException {
        isWhole = true;
        writing.close();
    }

    /** A writer that still writes gets an error. */
    void stopReading() {
        try {
            reading.close();
        } catch (IOException neverThrown) {
            throw new IllegalStateException("a pipe in memory could not be closed", neverThrown);
        }
    }

    @Override
    public void close() throws IOException {
        writing.close();
        reading.close();
    }
}
