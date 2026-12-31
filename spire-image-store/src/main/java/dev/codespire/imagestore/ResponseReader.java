package dev.codespire.imagestore;

import org.apache.hc.core5.http.ClassicHttpResponse;

import java.io.IOException;

/** Reads what is wanted of an answer while its connection is open. What it leaves unread is thrown away. */
@FunctionalInterface
interface ResponseReader<T> {

    T read(ClassicHttpResponse response) throws IOException;
}
