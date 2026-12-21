package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.orchestrator.security.OidcSubjects;
import io.quarkus.security.identity.SecurityIdentity;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ForbiddenException;
import org.eclipse.microprofile.jwt.JsonWebToken;

/** Keep the land command wire shape without coercing fractional revisions or numeric notes. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record WorkStopInput(JsonNode expectedRevision, JsonNode note) {
    WorkItemControl.LandRequest request(String id, SecurityIdentity identity) {
        if (expectedRevision == null || !expectedRevision.isIntegralNumber() || !expectedRevision.canConvertToLong()
                || expectedRevision.longValue() < 1 || note == null || !note.isTextual() || note.textValue().isBlank())
            throw new BadRequestException("The current work-item revision and a note are required");
        if (identity == null || identity.isAnonymous() || identity.getPrincipal() == null)
            throw new ForbiddenException("A verified operator identity is required");
        // A JWT without a subject must never fall back to a reassignable username.
        String subject = identity.getPrincipal() instanceof JsonWebToken jwt ? jwt.getSubject() : OidcSubjects.of(identity);
        if (subject == null || subject.isBlank()) throw new ForbiddenException("A verified operator identity is required");
        return new WorkItemControl.LandRequest(id, expectedRevision.longValue(), subject, note.textValue());
    }
}
