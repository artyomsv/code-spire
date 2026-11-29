package dev.codespire.runtime.k8s;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.runtime.ImageDescription;
import dev.codespire.runtime.RegistryCredential;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads an image's labels and its pin from the registry's HTTP API, with no daemon and no pod.
 *
 * <p>One resolution gives both: the pin is the {@code Docker-Content-Digest} of the first manifest answer for the
 * tag (the index digest for a multi-platform image, which is what a pull by digest resolves), and the labels are
 * those of the linux/amd64 config behind that same answer. A tag that moves between two reads cannot make them
 * describe different images.
 *
 * <p>The credential is sent to the token realm only, never to the registry, and only when it is for this
 * image's registry. A failure names the image and the status, never the reply body.
 */
public final class RegistryImageReader {

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);

    private static final int MAX_REDIRECTS = 3;

    /** One describe makes up to six requests; this bounds all of them together, bodies included. */
    private static final Duration DESCRIBE_DEADLINE = Duration.ofSeconds(90);

    private static final int MAX_DOCUMENT_BYTES = 4 * 1024 * 1024;

    private static final int MAX_TOKEN_REPLY_BYTES = 64 * 1024;

    private static final Set<String> LOOPBACK_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]");

    private static final String ACCEPT_MANIFESTS = "application/vnd.oci.image.index.v1+json, "
            + "application/vnd.docker.distribution.manifest.list.v2+json, "
            + "application/vnd.oci.image.manifest.v1+json, "
            + "application/vnd.docker.distribution.manifest.v2+json";

    private static final String DOCKER_HUB = "docker.io";

    private static final Set<String> DOCKER_HUB_ALIASES = Set.of("docker.io", "index.docker.io", "registry-1.docker.io");

    private static final Pattern CHALLENGE_PARAM = Pattern.compile("(\\w+)=\"([^\"]*)\"");

    private static final ObjectMapper JSON = new ObjectMapper();

    private final HttpClient http;

    private final RegistryCredential credential;

    private final Duration deadline;

    public RegistryImageReader(HttpClient http, RegistryCredential credentialOrNull) {
        this(http, credentialOrNull, DESCRIBE_DEADLINE);
    }

    RegistryImageReader(HttpClient http, RegistryCredential credentialOrNull, Duration deadline) {
        this.http = Objects.requireNonNull(http, "http");
        this.credential = credentialOrNull;
        this.deadline = Objects.requireNonNull(deadline, "deadline");
    }

    public ImageDescription describe(String image) {
        Reference reference = Reference.parse(image);
        Session session = new Session(reference, System.nanoTime() + deadline.toNanos());
        try {
            Reply first = session.get("manifests/" + reference.reference(), ACCEPT_MANIFESTS);
            JsonNode top = parse(first, image);
            String digest = first.digestHeader() != null ? first.digestHeader() : sha256(first.body());
            String pinned = reference.digestPinned() ? image : reference.repositoryAsWritten() + "@" + digest;

            JsonNode manifest = top;
            if (top.has("manifests")) {
                String child = platformManifestDigest(top, image);
                manifest = parse(session.get("manifests/" + child, ACCEPT_MANIFESTS), image);
            }
            String configDigest = manifest.path("config").path("digest").asText("");
            if (configDigest.isEmpty()) {
                throw new IllegalStateException("The registry's manifest for " + image + " names no config");
            }
            JsonNode config = parse(session.get("blobs/" + configDigest, "application/json"), image);
            return new ImageDescription(pinned, labelsOf(config.path("config").path("Labels")));
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read image " + image + " from its registry (" + e.getClass().getSimpleName() + ")", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Reading image " + image + " from its registry was interrupted", e);
        }
    }

    private static String platformManifestDigest(JsonNode index, String image) {
        JsonNode first = null;
        for (JsonNode entry : index.path("manifests")) {
            if (first == null) {
                first = entry;
            }
            JsonNode platform = entry.path("platform");
            if ("linux".equals(platform.path("os").asText()) && "amd64".equals(platform.path("architecture").asText())) {
                return entry.path("digest").asText();
            }
        }
        if (first == null || first.path("digest").asText("").isEmpty()) {
            throw new IllegalStateException("The registry's index for " + image + " lists no manifest");
        }
        return first.path("digest").asText();
    }

    private static Map<String, String> labelsOf(JsonNode labels) {
        Map<String, String> out = new LinkedHashMap<>();
        if (labels.isObject()) {
            labels.fields().forEachRemaining(e -> out.put(e.getKey(), e.getValue().asText()));
        }
        return out;
    }

    private static JsonNode parse(Reply reply, String image) throws IOException {
        try {
            return JSON.readTree(reply.body());
        } catch (IOException e) {
            // The parser's message can quote the reply, so it is not carried.
            throw new IOException("The registry's answer for " + image + " is not JSON");
        }
    }

    private static String sha256(byte[] body) {
        try {
            return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is mandatory in every JDK", e);
        }
    }

    private record Reply(int status, byte[] body, String digestHeader, String location) {
    }

    /** What a reference says: where the registry is, what repository, and which tag or digest. */
    record Reference(String registryHost, String repository, String repositoryAsWritten, String reference,
            boolean digestPinned) {

        static Reference parse(String image) {
            if (image == null || image.isBlank()) {
                throw new IllegalArgumentException("An image reference is required");
            }
            String name = image;
            String reference;
            boolean digest = false;
            int at = name.indexOf("@sha256:");
            if (at > 0) {
                reference = name.substring(at + 1);
                name = name.substring(0, at);
                digest = true;
                int slash = name.lastIndexOf('/');
                int colon = name.lastIndexOf(':');
                if (colon > slash) {
                    name = name.substring(0, colon);
                }
            } else {
                int slash = name.lastIndexOf('/');
                int colon = name.lastIndexOf(':');
                // A colon before the last slash is a registry port ("localhost:5000/agent"), not a tag.
                if (colon <= slash) {
                    throw new IllegalArgumentException("The image " + image + " has no tag: name a version or a digest");
                }
                reference = name.substring(colon + 1);
                name = name.substring(0, colon);
                if (reference.isEmpty() || reference.equals("latest")) {
                    throw new IllegalArgumentException("The image " + image
                            + " uses a floating tag: name a version or a digest");
                }
            }
            int slash = name.indexOf('/');
            String first = slash < 0 ? "" : name.substring(0, slash);
            boolean hasHost = slash > 0 && (first.contains(".") || first.contains(":") || first.equals("localhost"));
            String host = hasHost ? first : DOCKER_HUB;
            String path = hasHost ? name.substring(slash + 1) : name;
            if (DOCKER_HUB_ALIASES.contains(host.toLowerCase(Locale.ROOT))) {
                host = DOCKER_HUB;
            }
            if (host.equals(DOCKER_HUB) && !path.contains("/")) {
                path = "library/" + path;
            }
            return new Reference(host, path, name, reference, digest);
        }

        String apiHost() {
            return registryHost.equals(DOCKER_HUB) ? "registry-1.docker.io" : registryHost;
        }

        /** A local registry is spoken to in plain HTTP, as Docker does; every other one over HTTPS. */
        String scheme() {
            return isLoopbackHost(registryHost) ? "http" : "https";
        }
    }

    /** True only for exactly localhost, 127.0.0.1 or [::1], with or without a port; never a name that starts with one. */
    static boolean isLoopbackHost(String hostAndPort) {
        try {
            String host = URI.create("//" + hostAndPort).getHost();
            return host != null && LOOPBACK_HOSTS.contains(host.toLowerCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** A credential may travel to a token realm only over HTTPS, or to a loopback host. */
    static boolean mayCarryCredential(URI realm) {
        String scheme = realm.getScheme() == null ? "" : realm.getScheme().toLowerCase(Locale.ROOT);
        if (scheme.equals("https")) {
            return true;
        }
        return scheme.equals("http") && realm.getHost() != null && LOOPBACK_HOSTS.contains(realm.getHost().toLowerCase(Locale.ROOT));
    }

    /** Collects a body up to a limit, then cancels the stream and fails: a hostile registry cannot fill the heap. */
    private static final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {

        private final int limit;

        private final ByteArrayOutputStream collected = new ByteArrayOutputStream();

        private final CompletableFuture<byte[]> result = new CompletableFuture<>();

        private Flow.Subscription subscription;

        BoundedBody(int limit) {
            this.limit = limit;
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            subscription.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer buffer : buffers) {
                if (collected.size() + buffer.remaining() > limit) {
                    subscription.cancel();
                    result.completeExceptionally(new TooLarge());
                    return;
                }
                byte[] bytes = new byte[buffer.remaining()];
                buffer.get(bytes);
                collected.write(bytes, 0, bytes.length);
            }
        }

        @Override
        public void onError(Throwable throwable) {
            result.completeExceptionally(throwable);
        }

        @Override
        public void onComplete() {
            result.complete(collected.toByteArray());
        }

        @Override
        public CompletionStage<byte[]> getBody() {
            return result;
        }
    }

    private static final class TooLarge extends RuntimeException {
        TooLarge() {
            super(null, null, false, false);
        }
    }

    /** One describe: the token it was given, and the requests made with it, all under one deadline. */
    private final class Session {

        private final Reference reference;

        private final long deadlineNanos;

        private String bearer;

        Session(Reference reference, long deadlineNanos) {
            this.reference = reference;
            this.deadlineNanos = deadlineNanos;
        }

        Reply get(String suffix, String accept) throws IOException, InterruptedException {
            URI uri = URI.create(reference.scheme() + "://" + reference.apiHost() + "/v2/" + reference.repository() + "/" + suffix);
            HttpResponse<byte[]> response = send(uri, accept, bearer);
            if (response.statusCode() == 401 && bearer == null) {
                String challenge = response.headers().firstValue("WWW-Authenticate").orElse("");
                bearer = fetchToken(challenge);
                response = send(uri, accept, bearer);
            }
            for (int hops = 0; response.statusCode() / 100 == 3 && hops < MAX_REDIRECTS; hops++) {
                // A blob is commonly served from a CDN: the bearer token is for the registry, not for it.
                String location = response.headers().firstValue("Location").orElse("");
                if (location.isEmpty()) {
                    break;
                }
                response = send(uri.resolve(location), accept, null);
            }
            if (response.statusCode() != 200) {
                throw new IllegalStateException("The registry answered " + response.statusCode() + " for "
                        + reference.repositoryAsWritten() + ":" + reference.reference());
            }
            return new Reply(200, response.body(), response.headers().firstValue("Docker-Content-Digest").orElse(null), null);
        }

        private HttpResponse<byte[]> send(URI uri, String accept, String bearerOrNull) throws InterruptedException {
            HttpRequest.Builder request = HttpRequest.newBuilder(uri).GET().header("Accept", accept);
            if (bearerOrNull != null) {
                request.header("Authorization", "Bearer " + bearerOrNull);
            }
            return exchange(request, MAX_DOCUMENT_BYTES);
        }

        /** Sends with the time left of the describe's deadline; a body over the limit fails without being read on. */
        private HttpResponse<byte[]> exchange(HttpRequest.Builder request, int limit) throws InterruptedException {
            long remaining = deadlineNanos - System.nanoTime();
            if (remaining <= 0) {
                throw new IllegalStateException(timedOut());
            }
            CompletableFuture<HttpResponse<byte[]>> pending = http.sendAsync(
                    request.timeout(Duration.ofNanos(Math.min(remaining, REQUEST_TIMEOUT.toNanos()))).build(),
                    info -> new BoundedBody(limit));
            try {
                return pending.get(remaining, TimeUnit.NANOSECONDS);
            } catch (TimeoutException e) {
                pending.cancel(true);
                throw new IllegalStateException(timedOut(), e);
            } catch (ExecutionException e) {
                if (e.getCause() instanceof TooLarge) {
                    throw new IllegalStateException("A registry answer for " + reference.repositoryAsWritten() + ":"
                            + reference.reference() + " is larger than " + limit + " bytes");
                }
                throw new IllegalStateException("Cannot read image " + reference.repositoryAsWritten() + ":"
                        + reference.reference() + " from its registry (" + e.getCause().getClass().getSimpleName() + ")", e);
            }
        }

        private String timedOut() {
            return "Reading image " + reference.repositoryAsWritten() + ":" + reference.reference()
                    + " from its registry took longer than " + deadline;
        }

        private String fetchToken(String challenge) throws IOException, InterruptedException {
            Map<String, String> params = new LinkedHashMap<>();
            Matcher m = CHALLENGE_PARAM.matcher(challenge);
            while (m.find()) {
                params.put(m.group(1).toLowerCase(Locale.ROOT), m.group(2));
            }
            String realm = params.get("realm");
            if (!challenge.regionMatches(true, 0, "Bearer", 0, 6) || realm == null) {
                throw new IllegalStateException("The registry for " + reference.repositoryAsWritten()
                        + " asks for an authentication this reader does not speak");
            }
            StringBuilder url = new StringBuilder(realm).append(realm.contains("?") ? '&' : '?');
            if (params.containsKey("service")) {
                url.append("service=").append(URLEncoder.encode(params.get("service"), StandardCharsets.UTF_8)).append('&');
            }
            String scope = params.getOrDefault("scope", "repository:" + reference.repository() + ":pull");
            url.append("scope=").append(URLEncoder.encode(scope, StandardCharsets.UTF_8));
            URI tokenUri = URI.create(url.toString());
            HttpRequest.Builder request = HttpRequest.newBuilder(tokenUri).GET().header("Accept", "application/json");
            if (credentialIsForThisRegistry()) {
                if (!mayCarryCredential(tokenUri)) {
                    throw new IllegalStateException("The token realm of " + reference.repositoryAsWritten()
                            + " is not HTTPS: the registry credential was not sent");
                }
                String basic = credential.username() + ":" + credential.secret();
                request.header("Authorization", "Basic " + Base64.getEncoder().encodeToString(basic.getBytes(StandardCharsets.UTF_8)));
            }
            HttpResponse<byte[]> response = exchange(request, MAX_TOKEN_REPLY_BYTES);
            if (response.statusCode() != 200) {
                throw new IllegalStateException("The token service for " + reference.repositoryAsWritten()
                        + " answered " + response.statusCode());
            }
            JsonNode reply;
            try {
                reply = JSON.readTree(response.body());
            } catch (IOException e) {
                // As in parse(): the parser's message can quote the reply, and a token reply is a credential.
                throw new IOException("The token service for " + reference.repositoryAsWritten() + " answered no JSON");
            }
            String token = reply.path("token").asText(reply.path("access_token").asText(""));
            if (token.isEmpty()) {
                throw new IllegalStateException("The token service for " + reference.repositoryAsWritten() + " gave no token");
            }
            return token;
        }

        private boolean credentialIsForThisRegistry() {
            return credential != null && credential.registry() != null
                    && Reference.parse(credential.registry() + "/x:v").registryHost().equalsIgnoreCase(reference.registryHost());
        }
    }
}
