package dev.codespire.imagestore;

import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * One repository of one registry, over the registry API. A refusal is answered once for each request: a copy can outlive
 * its token, and one new token must be enough to go on.
 *
 * <p>Only the registry itself gets what {@link BearerTokens} holds. A place that it points to, for a layer or for an
 * upload, gets the request without it.
 */
final class RegistryRepository {

    /** Gives a layer to someone who reads it to its end. */
    @FunctionalInterface
    interface ContentReader<T> {

        T read(InputStream content) throws IOException;
    }

    static final String PULL = "pull";

    static final String PULL_AND_PUSH = "pull,push";

    static final String EVERYTHING = "pull,push,delete";

    private static final int LONGEST_DOCUMENT = 4 * 1024 * 1024;

    /** An answer to a write is empty or a few words. Reading it keeps the connection for the next request. */
    private static final int LONGEST_NOTE = 8 * 1024;

    private static final int MOST_REDIRECTS = 3;

    private static final int HTTPS_PORT = 443;

    private static final Set<String> DOCKER_HUB = Set.of("docker.io", "index.docker.io");

    private static final String DOCKER_HUB_API = "registry-1.docker.io";

    private final RegistryClient client;

    private final URI base;

    private final BearerTokens tokens;

    private volatile boolean hasLetIn;

    private RegistryRepository(RegistryClient client, String host, String repository, String actions,
            RegistryLogin loginOrNull) {
        this.client = client;
        this.base = URI.create("https://" + (DOCKER_HUB.contains(host) ? DOCKER_HUB_API : host) + "/v2/" + repository
                + "/");
        if (base.getHost() == null) {
            throw new ImageStoreException(ImageStoreFault.FORBIDDEN_ADDRESS);
        }
        this.tokens = new BearerTokens(client, "repository:" + repository + ":" + actions, loginOrNull);
    }

    /** A published image, read as a stranger. */
    static RegistryRepository published(RegistryClient client, String host, String repository) {
        return new RegistryRepository(client, host, repository, PULL, null);
    }

    /** An image in the operator's own registry. */
    static RegistryRepository own(RegistryClient client, RegistryLogin login, String image, String actions) {
        RegistryAddress address = login.address();
        return new RegistryRepository(client, address.host(), address.repository(image), actions, login);
    }

    /** Whether the registry has answered a request here. To ask for a login is no answer, and a fault of its own is none. */
    boolean hasLetIn() {
        return hasLetIn;
    }

    /** @param name a digest or a tag */
    byte[] manifest(String name) {
        return document("manifests/" + name, MediaTypes.ANY_MANIFEST);
    }

    byte[] config(String digest) {
        return document("blobs/" + digest, null);
    }

    private byte[] document(String path, String accept) {
        return ask(new Call("GET", at(path), accept, null, client.limits().document()), response -> {
            requireRead(response);
            return Answers.body(response, LONGEST_DOCUMENT, ImageStoreFault.BLOCK_CHANGED);
        });
    }

    /** Opens a layer. The reader checks what it gets. */
    <T> T layer(String digest, ContentReader<T> reader) {
        return ask(new Call("GET", at("blobs/" + digest), null, null, client.limits().layer()), response -> {
            requireRead(response);
            HttpEntity content = response.getEntity();
            return reader.read(content == null ? InputStream.nullInputStream() : content.getContent());
        });
    }

    boolean hasManifest(String digest) {
        return find("manifests/" + digest, MediaTypes.ANY_MANIFEST).isPresent();
    }

    /** Whether a tag names this very image. A registry that does not say which image it names counts as "no". */
    boolean isTagOf(String tag, String digest) {
        return find("manifests/" + tag, MediaTypes.ANY_MANIFEST).filter(digest::equals).isPresent();
    }

    boolean hasBlob(String digest) {
        return find("blobs/" + digest, null).isPresent();
    }

    /**
     * Gives the digest that the registry reports for something it has, or an empty text when it reports none. A registry
     * can answer "forbidden" for what does not exist yet. The write that follows shows which it is.
     */
    private Optional<String> find(String path, String accept) {
        return ask(new Call("HEAD", at(path), accept, null, client.limits().document()), response -> {
            if (Answers.isTrouble(response.getCode())) {
                throw new ImageStoreException(ImageStoreFault.UNREACHABLE);
            }
            Header digest = response.getFirstHeader("Docker-Content-Digest");
            return response.getCode() == 200 ? Optional.of(digest == null ? "" : digest.getValue()) : Optional.empty();
        });
    }

    void upload(byte[] content) {
        String digest = Digests.of(content);
        twice(() -> upload(digest, content.length, out -> out.write(content)));
    }

    /**
     * Sends one blob. The content cannot be sent again from here, because it can be a stream that is read already.
     *
     * @return false when the registry refused the content for its token. There is a new one now: open the content again
     */
    boolean upload(String digest, long size, StreamedBody.Writer content) {
        URI begin = at("blobs/uploads/");
        URI place = ask(new Call("POST", begin, null, null, client.limits().document()), response -> {
            requireWritten(response);
            return Answers.location(response, begin, ImageStoreFault.REFUSED_WRITE);
        });
        Reply<Void> sent = once(new Call("PUT", withDigest(place, digest), null, new StreamedBody(size, content),
                client.limits().layer()), response -> {
            requireWritten(response);
            return null;
        });
        if (sent.challenges() == null) {
            return true;
        }
        tokens.renew(sent.challenges());
        return false;
    }

    /** Tries an {@link #upload} again when its token was at its end. */
    static void twice(BooleanSupplier upload) {
        if (!upload.getAsBoolean() && !upload.getAsBoolean()) {
            throw new ImageStoreException(ImageStoreFault.REFUSED_LOGIN);
        }
    }

    /** @param name a digest or a tag */
    void putManifest(String name, String mediaType, byte[] content) {
        ask(new Call("PUT", at("manifests/" + name), null, new ByteArrayEntity(content, ContentType.create(mediaType)),
                client.limits().document()), response -> {
            requireWritten(response);
            return null;
        });
    }

    /** Asks for a deletion. Many registries refuse one, and that is no fault. */
    void delete(String path, Duration limit) {
        ask(new Call("DELETE", at(path), null, null, limit), response -> null);
    }

    private <T> T ask(Call call, ResponseReader<T> reader) {
        Reply<T> first = once(call, reader);
        if (first.challenges() == null) {
            return first.value();
        }
        tokens.renew(first.challenges());
        Reply<T> second = once(call, reader);
        if (second.challenges() == null) {
            return second.value();
        }
        throw tokens.refused(second.challenges());
    }

    private <T> Reply<T> once(Call call, ResponseReader<T> reader) {
        URI place = call.uri();
        for (int hop = 0; hop <= MOST_REDIRECTS; hop++) {
            URI asked = place;
            boolean isOwn = isOwn(asked);
            Reply<T> reply = client.send(call.at(asked), isOwn ? tokens.authorization() : null, response -> {
                if (isOwn && response.getCode() == 401) {
                    return new Reply<>(null, challenges(response), null);
                }
                if (!Answers.isTrouble(response.getCode())) {
                    hasLetIn = true;
                }
                if (call.isRead() && Answers.isRedirect(response.getCode())) {
                    return new Reply<>(null, null, Answers.location(response, asked, ImageStoreFault.UNREACHABLE));
                }
                return new Reply<>(reader.read(response), null, null);
            });
            if (reply.next() == null) {
                return reply;
            }
            place = reply.next();
        }
        throw new ImageStoreException(ImageStoreFault.UNREACHABLE);
    }

    private boolean isOwn(URI place) {
        return base.getHost().equalsIgnoreCase(place.getHost()) && port(base) == port(place);
    }

    private static int port(URI place) {
        return place.getPort() < 0 ? HTTPS_PORT : place.getPort();
    }

    private URI at(String path) {
        return base.resolve(path);
    }

    /** The place can have a query of its own, which the registry needs back. */
    private static URI withDigest(URI place, String digest) {
        return URI.create(place + (place.getRawQuery() == null ? "?" : "&") + "digest="
                + URLEncoder.encode(digest, StandardCharsets.UTF_8));
    }

    private static List<String> challenges(ClassicHttpResponse response) {
        return Arrays.stream(response.getHeaders("WWW-Authenticate")).map(Header::getValue).toList();
    }

    private static void requireRead(ClassicHttpResponse response) {
        int status = response.getCode();
        if (status == 401 || status == 403 || status == 404) {
            throw new ImageStoreException(ImageStoreFault.BLOCK_MISSING);
        }
        if (status != 200) {
            throw new ImageStoreException(ImageStoreFault.UNREACHABLE);
        }
    }

    private static void requireWritten(ClassicHttpResponse response) throws IOException {
        if (Answers.isTrouble(response.getCode())) {
            throw new ImageStoreException(ImageStoreFault.UNREACHABLE);
        }
        if (response.getCode() / 100 != 2) {
            throw new ImageStoreException(ImageStoreFault.REFUSED_WRITE);
        }
        Answers.skip(response, LONGEST_NOTE);
    }

    /**
     * @param challenges set when the registry wants to know who is asking
     * @param next       set when the answer is at another place
     */
    private record Reply<T>(T value, List<String> challenges, URI next) {
    }
}
