package dev.codespire.orchestrator.settings;

import dev.codespire.orchestrator.caps.CapPolicy;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.util.OptionalInt;
import java.util.OptionalLong;

/**
 * Read and set the fleet spend limits (spire-ui Settings -> General, Limits section) backed by
 * {@link CapPolicy}. Every field is optional: {@code null} means unlimited (three caps), the
 * default of {@value CapPolicy#DEFAULT_MAX_CHANGED_FILES} files ({@code maxChangedFiles}) or "use
 * the default window" (the window), and a {@code null} on write clears a previously stored limit back
 * to that state -- never {@code 0}, which is precisely how ADR-023's "unknown became zero" bug
 * entered and here would turn "no cap" into "cap of zero", refusing every review.
 */
@Path("/api/settings/caps")
@RolesAllowed("spire-admin")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class CapSettingsResource {

    @Inject
    AppSettingRepository settings;

    @Inject
    CapPolicy policy;

    public record CapSettingsView(Integer maxChangedFiles, Long maxDiffBytes, Long spendCapMillicents,
                                   Integer callCap, Long windowMinutes) {
    }

    @GET
    public CapSettingsView get() {
        return current();
    }

    @PUT
    @RolesAllowed("spire-admin")
    public CapSettingsView set(CapSettingsView body) {
        if (body == null) {
            throw badRequest("maxChangedFiles, maxDiffBytes, spendCapMillicents, callCap and "
                    + "windowMinutes are required (send null for a default: " + CapPolicy.DEFAULT_MAX_CHANGED_FILES
                    + " files for maxChangedFiles, unlimited for the other caps)");
        }
        requirePositiveOrNull(body.maxChangedFiles(), "maxChangedFiles");
        requireFilesAForgeServes(body.maxChangedFiles());
        requirePositiveOrNull(body.maxDiffBytes(), "maxDiffBytes");
        requirePositiveOrNull(body.spendCapMillicents(), "spendCapMillicents");
        requirePositiveOrNull(body.callCap(), "callCap");
        requirePositiveOrNull(body.windowMinutes(), "windowMinutes");
        requireAtMost(body.windowMinutes(), CapPolicy.MAX_WINDOW_MINUTES, "windowMinutes");

        store(CapPolicy.KEY_MAX_CHANGED_FILES, body.maxChangedFiles());
        store(CapPolicy.KEY_MAX_DIFF_BYTES, body.maxDiffBytes());
        store(CapPolicy.KEY_SPEND_CAP, body.spendCapMillicents());
        store(CapPolicy.KEY_CALLS, body.callCap());
        store(CapPolicy.KEY_WINDOW_MINUTES, body.windowMinutes());
        return current();
    }

    private CapSettingsView current() {
        return new CapSettingsView(
                nullableInt(policy.storedMaxChangedFiles()),
                nullableLong(policy.maxDiffBytes()),
                nullableLong(policy.spendCapMillicents()),
                nullableInt(policy.callCap()),
                policy.window().toMinutes());
    }

    // A blank stored value parses as unset (see CapPolicy), so writing "" is how a null in the
    // request body clears a previously stored limit -- there is no delete() on AppSettingRepository.
    private void store(String key, Number value) {
        settings.set(key, value == null ? "" : value.toString());
    }

    private static void requirePositiveOrNull(Number value, String field) {
        if (value != null && value.longValue() <= 0) {
            throw badRequest(field + " must be positive, or omitted/null for " + nullMeaning(field));
        }
    }

    /**
     * Only the window is bounded above, because only the window is arithmetic. The four caps are
     * compared, never added to an instant, so an implausibly large one is merely an unreachable limit;
     * {@code Duration.ofMinutes(huge)} fed to {@code Instant.now().minus(...)} throws, and it throws
     * inside the attention sweep (taking the whole panel down), inside the pre-spend gate and inside the
     * conversation gate (both dead-lettering). Accepted with a 200 and then fatal on every use is the
     * worst of the available answers.
     */
    private static void requireAtMost(Number value, long max, String field) {
        if (value != null && value.longValue() > max) {
            throw badRequest(field + " must be at most " + max + " (a year), or omitted/null for the "
                    + "default window");
        }
    }

    /** What a null clears the field back to: the file limit has a default, the other caps have none. */
    private static String nullMeaning(String field) {
        return "maxChangedFiles".equals(field)
                ? "the default of " + CapPolicy.DEFAULT_MAX_CHANGED_FILES + " files" : "unlimited";
    }

    /**
     * A limit above the ceiling would promise a review the paged GitHub read cannot give. The limit already
     * stored is let through unchanged: one saved above the ceiling before the ceiling existed must not block a
     * Save that changes another cap (review of artyomsv/code-spire#548).
     */
    private void requireFilesAForgeServes(Integer maxChangedFiles) {
        boolean isUnchanged = maxChangedFiles != null && policy.storedMaxChangedFiles().isPresent()
                && policy.storedMaxChangedFiles().getAsInt() == maxChangedFiles;
        if (!isUnchanged && maxChangedFiles != null && maxChangedFiles > CapPolicy.MAX_CHANGED_FILES_CEILING) {
            throw badRequest("maxChangedFiles must be at most " + CapPolicy.MAX_CHANGED_FILES_CEILING
                    + ", the most files a forge serves for one pull request, or omitted/null for the default of "
                    + CapPolicy.DEFAULT_MAX_CHANGED_FILES);
        }
    }

    private static Integer nullableInt(OptionalInt value) {
        return value.isPresent() ? value.getAsInt() : null;
    }

    private static Long nullableLong(OptionalLong value) {
        return value.isPresent() ? value.getAsLong() : null;
    }

    // BadRequestException(String) only sets the exception's own message, not the HTTP response
    // body -- the entity must be set explicitly so callers see the actionable error.
    private static BadRequestException badRequest(String message) {
        return new BadRequestException(Response.status(Response.Status.BAD_REQUEST).entity(message).build());
    }
}
