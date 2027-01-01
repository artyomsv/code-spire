package dev.codespire.imagestore;

import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpEntity;

import java.io.IOException;
import java.net.URI;

/** What several requests read of an answer. */
final class Answers {

    private Answers() {
    }

    /**
     * The body.
     *
     * @param tooLong when it is longer. It is never cut: the first part of a longer body can be the very bytes that were
     *                asked for
     */
    static byte[] body(ClassicHttpResponse response, int longest, ImageStoreFault tooLong) throws IOException {
        HttpEntity entity = response.getEntity();
        if (entity == null) {
            return new byte[0];
        }
        byte[] body = entity.getContent().readNBytes(longest + 1);
        if (body.length > longest) {
            throw new ImageStoreException(tooLong);
        }
        return body;
    }

    /** Reads a body that nobody needs, so that its connection can be used again. The rest of a long one is thrown away. */
    static void skip(ClassicHttpResponse response, int longest) throws IOException {
        HttpEntity entity = response.getEntity();
        if (entity != null) {
            entity.getContent().readNBytes(longest);
        }
    }

    /**
     * Where the answer points to. It can be any address: {@link RegistryClient} refuses a forbidden one when it is called.
     *
     * @param fault when the answer names no place
     */
    static URI location(ClassicHttpResponse response, URI asked, ImageStoreFault fault) {
        Header location = response.getFirstHeader("Location");
        if (location == null) {
            throw new ImageStoreException(fault);
        }
        try {
            return asked.resolve(location.getValue());
        } catch (IllegalArgumentException e) {
            throw new ImageStoreException(fault);
        }
    }

    /** A registry that has too much to do or a fault of its own says nothing about what was asked. */
    static boolean isTrouble(int status) {
        return status == 429 || status >= 500;
    }

    static boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }
}
