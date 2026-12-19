package dev.codespire.http.usage;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Optional;
import javax.net.ssl.SSLSession;

/** An HTTP answer made by hand: a status, headers and a text body. */
record TestResponse(int statusCode, HttpHeaders headers, String body) implements HttpResponse<String> {

    static TestResponse ok(HttpHeaders headers) {
        return new TestResponse(200, headers, "{}");
    }

    @Override
    public HttpRequest request() {
        return null;
    }

    @Override
    public Optional<HttpResponse<String>> previousResponse() {
        return Optional.empty();
    }

    @Override
    public Optional<SSLSession> sslSession() {
        return Optional.empty();
    }

    @Override
    public URI uri() {
        return URI.create("https://api.example.invalid/");
    }

    @Override
    public HttpClient.Version version() {
        return HttpClient.Version.HTTP_1_1;
    }
}
