package dev.codespire.worksource.jira;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.worksource.TrackerTime;
import dev.codespire.worksource.WorkIssueLocation;
import dev.codespire.worksource.WorkSourceException;
import dev.codespire.worksource.WorkTicket;
import java.util.HashSet;
import java.util.Set;

final class JiraTicket {
    private JiraTicket() {}

    static WorkTicket read(WorkIssueLocation found, JsonNode fields) {
        if (!fields.path("labels").isArray()) throw new WorkSourceException("Expected a complete array response.");
        Set<String> labels = new HashSet<>();
        for (JsonNode label : fields.path("labels")) {
            if (!label.isTextual() || label.asText().isBlank()) throw new WorkSourceException("Malformed current labels.");
            labels.add(label.asText());
        }
        JsonNode description = fields.path("description");
        if (!description.isMissingNode() && !description.isNull() && !description.isTextual()) throw new WorkSourceException("Unsupported Jira description format.");
        JsonNode status = fields.path("status");
        return new WorkTicket(found, fields.path("summary").asText(""), description.asText(""),
                status.path("name").asText(""), labels, TrackerTime.parse(fields.path("updated").asText("")), null, state(status));
    }

    private static WorkTicket.State state(JsonNode status) {
        return switch (status.path("statusCategory").path("key").asText("")) {
            case "done" -> WorkTicket.State.CLOSED;
            case "new", "indeterminate" -> WorkTicket.State.OPEN;
            default -> WorkTicket.State.UNKNOWN;
        };
    }
}
