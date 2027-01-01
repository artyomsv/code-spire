package dev.codespire.imagestore;

import org.apache.hc.core5.http.HttpEntity;

import java.net.URI;
import java.time.Duration;

/**
 * One request.
 *
 * @param accept what may come back, or null
 * @param body   what is sent, or null
 * @param limit  for the whole of it, the name lookup and the reading of the answer included
 */
record Call(String method, URI uri, String accept, HttpEntity body, Duration limit) {

    Call at(URI other) {
        return new Call(method, other, accept, body, limit);
    }

    /** Whether it changes nothing, so it may be sent on to where a registry points. */
    boolean isRead() {
        return method.equals("GET") || method.equals("HEAD");
    }
}
