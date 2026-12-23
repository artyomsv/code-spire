package dev.codespire.objectstore;

import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.PresignedGetObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedPutObjectRequest;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Supplier;

/**
 * One prefix of one bucket. Every call is made once, has a time limit, and fails with an {@link ObjectStoreException} that
 * holds a {@link StoreFault} and nothing else. An object is named relative to the prefix.
 */
public final class ObjectStore implements AutoCloseable {

    private static final int NOT_FOUND = 404;

    private static final int FORBIDDEN = 403;

    /** The longest life that S3 gives a signed link. */
    private static final Duration LONGEST_LINK = Duration.ofDays(7);

    private final StoreLocation location;

    private final S3Client client;

    private final S3Presigner signer;

    private ObjectStore(StoreConnection connection, HostLookup lookup) {
        this.location = connection.location();
        this.client = S3Clients.client(connection, lookup);
        this.signer = S3Clients.signer(connection);
    }

    /** Opens the store; nothing is sent before the first call. */
    public static ObjectStore open(StoreConnection connection) {
        return open(connection, HostLookup.SYSTEM);
    }

    static ObjectStore open(StoreConnection connection, HostLookup lookup) {
        return named(() -> new ObjectStore(connection, lookup));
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
        GetObjectRequest request = GetObjectRequest.builder()
                .bucket(location.bucket()).key(location.objectKey(name)).build();
        Optional<byte[]> found = named(() -> {
            try {
                return Optional.of(client.getObject(request, (answer, body) -> read(body, maxBytes)));
            } catch (NoSuchKeyException missing) {
                return Optional.empty();
            }
        });
        if (found.isPresent() && found.get().length > maxBytes) {
            throw new ObjectStoreException(StoreFault.OTHER);
        }
        return found;
    }

    /**
     * The size of an object, or empty when there is none. The answer has no body, so a missing bucket looks like a
     * missing object here, and every refusal is {@link StoreFault#ACCESS_DENIED}.
     */
    public OptionalLong size(String name) {
        String key = location.objectKey(name);
        return named(() -> {
            try {
                Long size = client.headObject(request -> request.bucket(location.bucket()).key(key)).contentLength();
                return OptionalLong.of(size == null ? 0 : size);
            } catch (AwsServiceException answered) {
                return sizeWithoutObject(answered);
            }
        });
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
        return named(() -> {
            PresignedPutObjectRequest signed = signer.presignPutObject(link -> link.signatureDuration(valid)
                    .putObjectRequest(put -> put.bucket(location.bucket()).key(key)));
            return link(signed.url().toString(), signed.expiration());
        });
    }

    /** A link that reads this one object. It is made here and sends nothing. */
    public SignedLink signedGet(String name, Duration life) {
        String key = location.objectKey(name);
        Duration valid = validLife(life);
        return named(() -> {
            PresignedGetObjectRequest signed = signer.presignGetObject(link -> link.signatureDuration(valid)
                    .getObjectRequest(get -> get.bucket(location.bucket()).key(key)));
            return link(signed.url().toString(), signed.expiration());
        });
    }

    @Override
    public void close() {
        client.close();
        signer.close();
    }

    private static SignedLink link(String address, Instant expiresAt) {
        return new SignedLink(URI.create(address), expiresAt);
    }

    private static Duration validLife(Duration life) {
        if (life.compareTo(Duration.ofSeconds(1)) < 0 || life.compareTo(LONGEST_LINK) > 0) {
            throw new IllegalArgumentException("a signed link lives from 1 second to " + LONGEST_LINK.toDays() + " days");
        }
        return life;
    }

    /** At most one byte more than allowed, so the caller sees that there was more. */
    private static byte[] read(AbortableInputStream body, int maxBytes) throws IOException {
        byte[] content = body.readNBytes(maxBytes + 1);
        if (content.length > maxBytes) {
            body.abort();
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
