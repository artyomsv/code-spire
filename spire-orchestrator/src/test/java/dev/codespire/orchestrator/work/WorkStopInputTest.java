package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.IntNode;
import com.fasterxml.jackson.databind.node.TextNode;
import io.quarkus.security.runtime.QuarkusSecurityIdentity;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ForbiddenException;
import java.util.Set;
import org.eclipse.microprofile.jwt.JsonWebToken;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WorkStopInputTest {
    private final WorkStopInput input = new WorkStopInput(IntNode.valueOf(1), TextNode.valueOf("TEST-stop"));

    @Test
    void missingIdentityAndMissingJwtSubjectCannotReachTheStore() {
        WorkItemResource resource = new WorkItemResource();
        assertThrows(ForbiddenException.class, () -> resource.stopLand("TEST-item", input));
        resource.identity = QuarkusSecurityIdentity.builder().setPrincipal(new JsonWebToken() {
            @Override public String getName() { return "TEST-reassignable"; }
            @Override public Set<String> getClaimNames() { return Set.of(); }
            @Override public <T> T getClaim(String claimName) { return null; }
        }).build();
        assertThrows(ForbiddenException.class, () -> resource.stopLand("TEST-item", input));
    }

    @Test
    void controlAlsoValidatesDirectCommands() {
        WorkItemControl control = new WorkItemControl();
        String id = "work-v1-" + "0".repeat(64);
        assertThrows(BadRequestException.class, () -> control.stopLand(null));
        assertThrows(BadRequestException.class, () -> control.stopLand(new WorkItemControl.LandRequest(id, 0, "TEST-user", "TEST-stop")));
        assertThrows(BadRequestException.class, () -> control.stopLand(new WorkItemControl.LandRequest(id, 1, " ", "TEST-stop")));
        assertThrows(BadRequestException.class, () -> control.stopLand(new WorkItemControl.LandRequest(id, 1, "TEST-user", " ")));
    }
}
