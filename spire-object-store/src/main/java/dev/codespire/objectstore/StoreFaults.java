package dev.codespire.objectstore;

import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.exception.ApiCallAttemptTimeoutException;
import software.amazon.awssdk.core.exception.ApiCallTimeoutException;

import javax.net.ssl.SSLException;
import java.io.IOException;
import java.util.Map;

/** Gives a failure of the client library its one name. */
final class StoreFaults {

    /** The error codes of S3 that have a name of their own. */
    private static final Map<String, StoreFault> BY_CODE = Map.of(
            "AccessDenied", StoreFault.ACCESS_DENIED,
            "InvalidAccessKeyId", StoreFault.ACCESS_DENIED,
            "SignatureDoesNotMatch", StoreFault.ACCESS_DENIED,
            "NoSuchBucket", StoreFault.NO_SUCH_BUCKET,
            "PermanentRedirect", StoreFault.REGION_MISMATCH,
            "AuthorizationHeaderMalformed", StoreFault.REGION_MISMATCH);

    private StoreFaults() {
    }

    static StoreFault of(RuntimeException failure) {
        if (failure instanceof AwsServiceException answered) {
            return BY_CODE.getOrDefault(codeOf(answered), StoreFault.OTHER);
        }
        if (failure instanceof ApiCallTimeoutException || failure instanceof ApiCallAttemptTimeoutException) {
            return StoreFault.UNREACHABLE;
        }
        // The address check first: it is an IOException too. TLS next, for the same reason.
        if (hasCause(failure, ForbiddenAddressException.class)) {
            return StoreFault.ADDRESS_REFUSED;
        }
        if (hasCause(failure, SSLException.class)) {
            return StoreFault.TLS;
        }
        return hasCause(failure, IOException.class) ? StoreFault.UNREACHABLE : StoreFault.OTHER;
    }

    /** The error code of the answer, or an empty text: an answer to HEAD has no body, so it has no code. */
    static String codeOf(AwsServiceException answered) {
        AwsErrorDetails details = answered.awsErrorDetails();
        return details == null || details.errorCode() == null ? "" : details.errorCode();
    }

    private static boolean hasCause(Throwable failure, Class<? extends Throwable> type) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (type.isInstance(cause)) {
                return true;
            }
        }
        return false;
    }
}
