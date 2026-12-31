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

    /** The body. One that is longer than it may be comes back cut, and no check of its content accepts that. */
    static byte[] body(ClassicHttpResponse response, int longest) throws IOException {
        HttpEntity entity = response.getEntity();
        if (entity == null) {
            return new byte[0];
        }
        return entity.getContent().readNBytes(longest);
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
