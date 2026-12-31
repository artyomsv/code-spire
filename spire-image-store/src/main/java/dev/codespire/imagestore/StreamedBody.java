package dev.codespire.imagestore;

import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.entity.AbstractHttpEntity;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** The body of an upload, which is written once and straight to the connection. Its length is known before. */
final class StreamedBody extends AbstractHttpEntity {

    /** Writes exactly as many bytes as were announced, or throws. */
    @FunctionalInterface
    interface Writer {

        void write(OutputStream out) throws IOException;
    }

    private final long size;

    private final Writer writer;

    StreamedBody(long size, Writer writer) {
        super(ContentType.APPLICATION_OCTET_STREAM, null);
        this.size = size;
        this.writer = writer;
    }

    @Override
    public void writeTo(OutputStream out) throws IOException {
        writer.write(out);
    }

    @Override
    public long getContentLength() {
        return size;
    }

    @Override
    public boolean isRepeatable() {
        return false;
    }

    @Override
    public boolean isStreaming() {
        return true;
    }

    @Override
    public InputStream getContent() {
        throw new UnsupportedOperationException("the body is only written");
    }

    @Override
    public void close() {
        // Whoever opened the content closes it.
    }
}
