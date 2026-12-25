package dev.codespire.objectstore;

import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.awscore.presigner.PresignedRequest;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.core.sync.ResponseTransformer;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.time.Duration;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Supplier;

/**
 * One prefix of one bucket. Every call is made once, has a time limit, and fails with an {@link ObjectStoreException} that
 * holds a {@link StoreFault} and nothing else. An object is named relative to the prefix.
 */
public final class ObjectStore implements AutoCloseable {

    /** The longest that a call may last, but for {@link #read}, which is told its own limit. */
    public static final Duration CALL_LIMIT = S3Clients.CALL_LIMIT;

    private static final int NOT_FOUND = 404;

    private static final int FORBIDDEN = 403;

    /** The longest life that S3 gives a signed link. */
    private static final Duration LONGEST_LINK = Duration.ofDays(7);

    private final StoreLocation location;

    private final S3Client client;

    private final S3Presigner signer;

    private ObjectStore(StoreLocation location, S3Client client, S3Presigner signer) {
        this.location = location;
        this.client = client;
        this.signer = signer;
    }

    /** Opens the store; nothing is sent before the first call. */
    public static ObjectStore open(StoreConnection connection) {
        return open(connection, HostLookup.SYSTEM);
    }

    static ObjectStore open(StoreConnection connection, HostLookup lookup) {
        return named(() -> open(connection.location(), S3Clients.client(connection, lookup),
                () -> S3Clients.signer(connection)));
    }

    /** Closes the client when the signer cannot be made: the caller gets no store to close. */
    static ObjectStore open(StoreLocation location, S3Client client, Supplier<S3Presigner> signer) {
        try {
            return new ObjectStore(location, client, signer.get());
        } catch (RuntimeException failure) {
            client.close();
            throw failure;
        }
    }

    /** Stores the object, or replaces the one with this name. */
    public void put(String name, byte[] content) {
        PutObjectRequest request = PutObjectRequest.builder()
                .bucket(location.bucket()).key(location.objectKey(name)).build();
        named(() -> client.putObject(request, RequestBody.fromBytes(content)));
    }

    /**
     * Reads an object.
     *
     * @param maxBytes a longer object fails with {@link StoreFault#OTHER}, so no answer can fill the memory
     * @return its content, or empty when there is no such object
     */
    public Optional<byte[]> get(String name, int maxBytes) {
        if (maxBytes < 0) {
            throw new IllegalArgumentException("the limit of a read must not be negative");
        }
        GetObjectRequest request = GetObjectRequest.builder()
                .bucket(location.bucket()).key(location.objectKey(name)).build();
        return named(() -> contentOf(request, (answer, body) -> read(body, maxBytes)));
    }

    /** What takes the content of an object while it arrives. */
    @FunctionalInterface
    public interface ContentReader<T> {

        /** @return what the caller of {@link ObjectStore#read} gets, never null. It need not read to the end */
        T read(InputStream content) throws IOException;
    }

    /**
     * Hands the content of an object to a reader while it arrives, so an object of any size takes no memory. A reader that
     * fails with an {@link IOException} is {@link StoreFault#UNREACHABLE}, because a cut connection looks the same.
     *
     * @param limit for the whole call, in place of the short limit of every other call
     * @return what the reader gave, or empty when there is no such object
     */
    public <T> Optional<T> read(String name, Duration limit, ContentReader<T> reader) {
        GetObjectRequest request = GetObjectRequest.builder()
                .bucket(location.bucket()).key(location.objectKey(name))
                .overrideConfiguration(own -> own.apiCallTimeout(limit)).build();
        return named(() -> contentOf(request, (answer, body) -> handed(body, reader)));
    }

    /** The connection is cut after the reader: closing the content would first read all that is left of it. */
    private static <T> T handed(AbortableInputStream body, ContentReader<T> reader) throws IOException {
        try {
            return reader.read(new FilterInputStream(body) {
                @Override
                public void close() {
                    // The end of handed cuts the connection.
                }
            });
        } finally {
            body.abort();
        }
    }

    private <T> Optional<T> contentOf(GetObjectRequest request, ResponseTransformer<GetObjectResponse, T> reader) {
        try {
            return Optional.of(client.getObject(request, reader));
        } catch (NoSuchKeyException missing) {
            return Optional.empty();
        }
    }

    /**
     * The size of an object, or empty when there is none. The answer has no body, so a missing bucket looks like a
     * missing object here, and every refusal is {@link StoreFault#ACCESS_DENIED}. An answer that does not say the size
     * is {@link StoreFault#OTHER}: it must not look like an empty object.
     */
    public OptionalLong size(String name) {
        String key = location.objectKey(name);
        return named(() -> sizeOf(key));
    }

    private OptionalLong sizeOf(String key) {
        Long size;
        try {
            size = client.headObject(request -> request.bucket(location.bucket()).key(key)).contentLength();
        } catch (AwsServiceException answered) {
            return sizeWithoutObject(answered);
        }
        if (size == null || size < 0) {
            throw new ObjectStoreException(StoreFault.OTHER);
        }
        return OptionalLong.of(size);
    }

    private static OptionalLong sizeWithoutObject(AwsServiceException answered) {
        if (answered.statusCode() == NOT_FOUND) {
            return OptionalLong.empty();
        }
        if (answered.statusCode() == FORBIDDEN) {
            throw new ObjectStoreException(StoreFault.ACCESS_DENIED);
        }
        throw answered;
    }

    /** Deletes an object. One that does not exist is no fault. */
    public void delete(String name) {
        String key = location.objectKey(name);
        named(() -> client.deleteObject(request -> request.bucket(location.bucket()).key(key)));
    }

    /** A link that writes this one object. It is made here and sends nothing. */
    public SignedLink signedPut(String name, Duration life) {
        String key = location.objectKey(name);
        Duration valid = validLife(life);
        return named(() -> link(signer.presignPutObject(link -> link.signatureDuration(valid)
                .putObjectRequest(put -> put.bucket(location.bucket()).key(key)))));
    }

    /** A link that reads this one object. It is made here and sends nothing. */
    public SignedLink signedGet(String name, Duration life) {
        String key = location.objectKey(name);
        Duration valid = validLife(life);
        return named(() -> link(signer.presignGetObject(link -> link.signatureDuration(valid)
                .getObjectRequest(get -> get.bucket(location.bucket()).key(key)))));
    }

    /** Closes both, also when one of them fails to close. */
    @Override
    public void close() {
        named(this::closeBoth);
    }

    private Void closeBoth() {
        try (S3Client first = client; S3Presigner second = signer) {
            return null;
        }
    }

    private static SignedLink link(PresignedRequest signed) {
        return new SignedLink(URI.create(signed.url().toString()), signed.expiration());
    }

    private static Duration validLife(Duration life) {
        if (life.compareTo(Duration.ofSeconds(1)) < 0 || life.compareTo(LONGEST_LINK) > 0) {
            throw new IllegalArgumentException("a signed link lives from 1 second to " + LONGEST_LINK.toDays() + " days");
        }
        return life;
    }

    /** The whole body, or a fault when it is longer than allowed. */
    private static byte[] read(AbortableInputStream body, int maxBytes) throws IOException {
        byte[] content = body.readNBytes(maxBytes);
        if (content.length == maxBytes && body.read() != -1) {
            body.abort();
            throw new ObjectStoreException(StoreFault.OTHER);
        }
        return content;
    }

    /** Every failure, not only those of the library's own type: the text of any of them could hold the address. */
    private static <T> T named(Supplier<T> call) {
        try {
            return call.get();
        } catch (ObjectStoreException alreadyNamed) {
            throw alreadyNamed;
        } catch (RuntimeException failure) {
            throw new ObjectStoreException(StoreFaults.of(failure));
        }
    }
}
