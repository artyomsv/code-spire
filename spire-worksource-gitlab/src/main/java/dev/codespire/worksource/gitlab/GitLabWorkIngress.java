package dev.codespire.worksource.gitlab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.port.RawWebhook;
import dev.codespire.contract.scm.ForgeOrigin;
import dev.codespire.scm.gitlab.GitLabIngress;
import dev.codespire.scm.gitlab.GitLabNoteReaders;
import dev.codespire.worksource.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;

/** Existing constant-time GitLab token verification, followed by project-bound issue control facts. */
public final class GitLabWorkIngress implements WorkSourceIngress {
    private final GitLabIngress signatures;
    private final ObjectMapper mapper;
    public GitLabWorkIngress(String secret, ObjectMapper mapper) {
        signatures = new GitLabIngress(secret, mapper, Set.of()); this.mapper = mapper;
    }
    @Override public List<WorkSourceSignal> translate(Map<String,String> headers, byte[] body, String configuredOrigin) {
        if (!signatures.verifySignature(new RawWebhook(headers,body))) throw new WorkSourceException("Invalid GitLab work-source token.");
        String kind = headers.entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase("X-Gitlab-Event")).map(Map.Entry::getValue).findFirst().orElse("");
        if (!Set.of("Issue Hook","Note Hook").contains(kind)) return List.of();
        try {
            JsonNode root = mapper.readTree(body), project = root.path("project"), attributes=root.path("object_attributes");
            boolean comment="Note Hook".equals(kind);
            if(comment && !"Issue".equals(attributes.path("noteable_type").asText()))return List.of();
            if(comment && (attributes.path("system").asBoolean(false) || !"create".equals(attributes.path("action").asText("create"))))return List.of();
            JsonNode issue=comment?root.path("issue"):attributes;
            if (!(comment?"note":"issue").equals(root.path("object_kind").asText())) throw new IllegalArgumentException("Not an issue hook");
            String scope = project.path("path_with_namespace").asText();
            if (!scope.matches("[A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.-]+)+")
                    || Arrays.stream(scope.split("/")).anyMatch(s -> s.equals(".") || s.equals(".."))) throw new IllegalArgumentException("Invalid scope");
            String projectId = id(project.path("id"));
            if (!projectId.equals(id(issue.path("project_id")))) throw new IllegalArgumentException("Issue project mismatch");
            WorkIssueRef ref = new WorkIssueRef(WorkSourceType.GITLAB, ForgeOrigin.of(configuredOrigin), projectId, id(issue.path("id")));
            String number = id(issue.path("iid"));
            WorkIssueLocation location = new WorkIssueLocation(ref, number, URI.create(ForgeOrigin.of(configuredOrigin) + "/" + scope + "/-/issues/" + number));
            if(!comment && "delete".equals(attributes.path("action").asText()))
                return List.of(new WorkSourceSignal(scope,location,null,new WorkSourceActivity("retired:"+ref.issueId(),root.path("user").path("id").asText(null),null,null,true,
                        WorkSourceActivity.Retirement.DELETED)));
            if(comment) {
                String actor=root.path("user").path("id").isIntegralNumber()?id(root.path("user").path("id")):null;
                WorkSourceActivity written=WorkSourceActivity.comment(id(attributes.path("id")),actor,attributes.path("note").asText(""))
                        .at(time(attributes.path("created_at")));
                return List.of(new WorkSourceSignal(scope,location,null,GitLabNoteReaders.unrestricted(root)?written.withoutRestriction():written));
            }
            JsonNode delta = root.path("changes").path("labels");
            if (delta.isMissingNode()) return List.of(new WorkSourceSignal(scope, location, null));
            Set<String> before = labels(delta.path("previous")), after = labels(delta.path("current"));
            String actor = root.path("user").isMissingNode() || root.path("user").isNull() ? null : id(root.path("user").path("id"));
            Instant time = Instant.parse(issue.path("updated_at").asText().replace(" UTC", "Z").replace(' ', 'T'));
            String delivery = "webhook-" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
            List<WorkSourceSignal> result = new ArrayList<>();
            for (String label : after) if (!before.contains(label)) result.add(signal(scope,location,delivery,label,LabelEvent.Action.ADD,actor,time));
            for (String label : before) if (!after.contains(label)) result.add(signal(scope,location,delivery,label,LabelEvent.Action.REMOVE,actor,time));
            return result.isEmpty() ? List.of(new WorkSourceSignal(scope,location,null)) : List.copyOf(result);
        } catch (Exception invalid) { throw new WorkSourceException("Malformed GitLab work-source control facts."); }
    }
    private static WorkSourceSignal signal(String scope, WorkIssueLocation issue, String delivery, String label, LabelEvent.Action action, String actor, Instant time) {
        String eventId = delivery + ":" + action + ":" + Base64.getUrlEncoder().withoutPadding().encodeToString(label.getBytes(StandardCharsets.UTF_8));
        return new WorkSourceSignal(scope,issue,new LabelEvent(eventId,issue.ref(),label,action,actor,time,null,LabelEvent.Origin.WEBHOOK));
    }
    private static Set<String> labels(JsonNode array) {
        if (!array.isArray()) throw new IllegalArgumentException("Missing label delta");
        Set<String> labels = new TreeSet<>();
        for (JsonNode node : array) {
            String name = node.path("title").asText();
            if (name.isBlank()) throw new IllegalArgumentException("Missing label title"); labels.add(name);
        }
        return labels;
    }
    /** GitLab sends "2026-09-13 12:00:00 UTC" or an ISO time. Null when it sent no readable one. */
    private static Instant time(JsonNode node) {
        try { return node.isTextual() ? Instant.parse(node.textValue().replace(" UTC", "Z").replace(' ', 'T')) : null; }
        catch (java.time.format.DateTimeParseException unreadable) { return null; }
    }
    private static String id(JsonNode node) {
        if (!node.isIntegralNumber() || !node.canConvertToLong() || node.longValue() < 1) throw new IllegalArgumentException("Missing stable identity");
        return node.asText();
    }
}
