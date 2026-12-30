package dev.codespire.worksource.gitlab;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.context.gitlab.*;
import dev.codespire.contract.scm.ForgeOrigin;
import dev.codespire.http.AccessLost;
import dev.codespire.http.HttpRateLimit;
import dev.codespire.http.PinnedJsonResponse;
import dev.codespire.http.PinnedJsonWriter;
import dev.codespire.worksource.*;
import java.net.URI;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/** Project-scoped GitLab issue evidence; label definitions and issue authors grant no authority. */
public final class GitLabWorkSource implements WorkSource {
    private static final String UNAVAILABLE = "Tracker evidence is unavailable; check the selected account and scope.";
    private final GitLabIssueClient read;
    private final PinnedJsonWriter write;
    private final ObjectMapper mapper;
    private final String origin;
    private final String base;
    private final Scope scope;
    public record Scope(String projectId, String name, URI htmlUrl) {}

    public GitLabWorkSource(GitLabIssueConfig config, ObjectMapper mapper, String projectId, String name) {
        this.read = new GitLabIssueClient(config, mapper.copy().enable(
                DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS));
        this.write = GitLabApiConnection.writer(config, mapper);
        this.mapper = mapper;
        this.base = config.baseUrl().replaceAll("/+$", "");
        this.origin = ForgeOrigin.of(base);
        this.scope = resolveScope(read, name);
        if (!scope.projectId().equals(projectId)) throw failure("Project identity changed; repair this source.");
    }

    public static Scope resolveScope(GitLabIssueConfig config, ObjectMapper mapper, String name) {
        return resolveScope(new GitLabIssueClient(config, mapper), name);
    }
    private static Scope resolveScope(GitLabIssueClient read, String name) {
        if (name == null || !name.matches("[A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.-]+)+")
                || Arrays.stream(name.split("/")).anyMatch(s -> s.equals(".") || s.equals("..")))
            throw failure("Select a GitLab namespace/project scope.");
        JsonNode project = evidence(read, "/api/v4/projects/" + GitLabIssueClient.encodePath(name)).body();
        if (!name.equals(project.path("path_with_namespace").asText())) throw failure("Project scope did not match.");
        URI link = URI.create(project.path("web_url").asText());
        if (!Set.of("http", "https").contains(link.getScheme()) || link.getHost() == null || link.getUserInfo() != null)
            throw failure("Invalid project URL.");
        return new Scope(id(project.path("id")), name, link);
    }
    @Override public Set<Capability> capabilities() { return Set.of(Capability.values()); }
    @Override public String capabilityDetail() { return "Polling and authenticated issue webhooks are supported."; }

    @Override public WorkPage<WorkIssueLocation> candidates(String cursor) {
        WorkPage<ListedIssue> page = listedIssues(cursor);
        return new WorkPage<>(page.items().stream().map(ListedIssue::issue).toList(), page.nextCursor());
    }

    @Override public WorkPage<ListedIssue> listedIssues(String cursor) { return listedIssues(cursor, null); }

    @Override public WorkPage<ListedIssue> listedIssues(String cursor, Instant since) {
        String changed = since == null ? "" : "&updated_after=" + since.truncatedTo(ChronoUnit.SECONDS);
        int page = page(cursor);
        String path = projectPath() + "/issues";
        PinnedJsonResponse response = ticketEvidence(read, path + "?state=all&scope=all&order_by=created_at&sort=asc&per_page=100&page=" + page + changed);
        requireArray(response.body());
        List<ListedIssue> result = new ArrayList<>();
        for (JsonNode issue : response.body()) result.add(listed(location(issue), issue.path("labels")).titled(title(issue)));
        return new WorkPage<>(result, next(response, path, page));
    }
    private static TicketTitle title(JsonNode issue) {
        JsonNode text = issue.path("title");
        return text.isTextual() ? new TicketTitle(text.asText(), TrackerTime.parse(issue.path("updated_at").asText(""))) : null;
    }
    /** Labels the list does not state in full are unknown, so the ticket itself is read. */
    private static ListedIssue listed(WorkIssueLocation issue, JsonNode labels) {
        if (!labels.isArray()) return ListedIssue.unknown(issue);
        Set<String> names = new HashSet<>();
        for (JsonNode label : labels)
            if (!label.isTextual() || label.asText().isBlank() || !names.add(label.asText())) return ListedIssue.unknown(issue);
        return ListedIssue.known(issue, names);
    }
    @Override public WorkIssueLocation resolve(String issueKey) {
        if (issueKey == null || !issueKey.matches("[1-9][0-9]*")) throw failure("Enter an issue number in this source.");
        WorkIssueLocation found = location(ticketEvidence(read, projectPath() + "/issues/" + issueKey).body());
        if (!issueKey.equals(found.issueKey())) throw failure("The resolved issue number changed.");
        return found;
    }

    @Override public Fetch fetch(WorkIssueLocation issue) {
        try {
            requireIssue(issue);
            JsonNode node = ticketEvidence(read, issuePath(issue)).body();
            if (node.has("source_branch") || node.has("target_branch") || node.has("merge_status"))
                return new Fetch.Unavailable("The selected coordinate is a merge request.");
            WorkIssueLocation found = location(node);
            if (!found.ref().equals(issue.ref()) || !found.issueKey().equals(issue.issueKey()))
                return new Fetch.Unavailable("The issue identity changed.");
            requireArray(node.path("labels"));
            Set<String> labels = new HashSet<>();
            for (JsonNode label : node.path("labels")) {
                if (!label.isTextual() || label.asText().isBlank()) throw failure("Malformed current labels.");
                labels.add(label.asText());
            }
            String status = node.path("state").asText("");
            WorkTicket.State state = switch (status) {
                case "opened" -> WorkTicket.State.OPEN;
                case "closed" -> WorkTicket.State.CLOSED;
                default -> WorkTicket.State.UNKNOWN;
            };
            return new Fetch.Found(new WorkTicket(found, node.path("title").asText(""), node.path("description").asText(""),
                    status, labels, TrackerTime.parse(node.path("updated_at").asText("")), null, state));
        } catch (RuntimeException unavailable) {
            // Private/confidential issues can be hidden by 404; token failures never prove deletion.
            return new Fetch.Unavailable("GitLab ticket unavailable; check the account and project scope.",
                    unavailable instanceof WorkSourceException safe && safe.accessLost(), WorkSourceException.retryAtOf(unavailable));
        }
    }
    @Override public WorkPage<LabelEvent> labelEvents(WorkIssueLocation issue, String cursor) {
        requireIssue(issue);
        int page = page(cursor);
        String path = issuePath(issue) + "/resource_label_events";
        PinnedJsonResponse response = evidence(read, path + "?per_page=100&page=" + page);
        requireArray(response.body());
        List<LabelEvent> events = new ArrayList<>();
        for (JsonNode event : response.body()) {
            if (!"Issue".equals(event.path("resource_type").asText()) || !issue.ref().issueId().equals(id(event.path("resource_id"))))
                throw failure("Label event belongs to another resource.");
            String action = event.path("action").asText();
            if (!Set.of("add", "remove").contains(action)) throw failure("Unknown label action.");
            String label = event.path("label").path("name").asText("");
            if (label.isBlank()) throw failure("Missing label name.");
            String actor = event.path("user").isNull() || event.path("user").isMissingNode() ? null : id(event.path("user").path("id"));
            events.add(new LabelEvent(id(event.path("id")), issue.ref(), label,
                    action.equals("add") ? LabelEvent.Action.ADD : LabelEvent.Action.REMOVE, actor,
                    Instant.parse(event.path("created_at").asText()), null, LabelEvent.Origin.AUDIT_TRAIL));
        }
        return new WorkPage<>(events, next(response, path, page));
    }

    @Override public String comment(WorkIssueLocation issue, String text, String effectId) {
        return write(issue, new Reply(null, text, effectId), () -> true);
    }
    @Override public String reply(WorkIssueLocation issue, Reply reply) {
        return write(issue, reply, () -> GitLabCommentReaders.unrestrictedNow(read, issuePath(issue), reply.commentId()));
    }
    private String write(WorkIssueLocation issue, Reply said, BooleanSupplier wanted) {
        String body = WorkEffectMarker.body(said.text(), said.effectId());
        return CommentWrite.once(() -> findComment(issue, said.text(), said.effectId()), wanted,
                () -> id(post(issuePath(issue) + "/notes", json(Map.of("body", body))).path("id")));
    }
    @Override public String findComment(WorkIssueLocation issue, String text, String effectId) {
        requireFetched(issue);
        String body = WorkEffectMarker.body(text, effectId);
        String path = issuePath(issue) + "/notes";
        String cursor = null;
        // An incomplete search is an unavailable write, never permission to duplicate a comment.
        for (int pages = 0; pages < 20; pages++) {
            int page = page(cursor);
            PinnedJsonResponse response = evidence(read, path + "?sort=asc&order_by=created_at&per_page=100&page=" + page);
            requireArray(response.body());
            for (JsonNode note : response.body()) if (body.equals(note.path("body").asText())) return id(note.path("id"));
            cursor = next(response, path, page);
            if (cursor == null) return null;
        }
        throw failure("Comment recovery search is incomplete; no write was sent.");
    }
    @Override public boolean transitionApplied(WorkIssueLocation issue, String transitionId, String effectId) {
        WorkEffectMarker.of(effectId);
        if (!Set.of("close", "reopen").contains(transitionId)) throw failure("GitLab transitions are close or reopen.");
        return (transitionId.equals("close") ? "closed" : "opened").equals(requireFetched(issue).trackerStatus());
    }
    @Override public void transition(WorkIssueLocation issue, String transitionId, String effectId) {
        WorkEffectMarker.of(effectId);
        if (!Set.of("close", "reopen").contains(transitionId)) throw failure("GitLab transitions are close or reopen.");
        WorkTicket ticket = WorkSourceException.beforeWrite(() -> requireFetched(issue));
        String target = transitionId.equals("close") ? "closed" : "opened";
        if (target.equals(ticket.trackerStatus())) return;
        JsonNode ack = put(issuePath(issue), json(Map.of("state_event", transitionId)));
        if (!issue.ref().issueId().equals(id(ack.path("id"))) || !target.equals(ack.path("state").asText()))
            throw failure("Transition acknowledgement did not match the issue and state.");
    }
    private WorkTicket requireFetched(WorkIssueLocation issue) {
        Fetch current = fetch(issue);
        if (current instanceof Fetch.Found found) return found.ticket();
        throw new WorkSourceException("The issue identity could not be refreshed; no write was sent.", current.accessLost());
    }
    private String json(Object body) {
        try { return mapper.writeValueAsString(body); }
        catch (Exception invalid) { throw failure("Invalid tracker effect."); }
    }
    private JsonNode post(String path, String body) {
        try { return write.post(path,body); }
        catch (RuntimeException unknown) { throw failure("Tracker write outcome is unknown."); }
    }
    private JsonNode put(String path, String body) {
        try { return write.put(path,body); }
        catch (RuntimeException unknown) { throw failure("Tracker write outcome is unknown."); }
    }
    private WorkIssueLocation location(JsonNode node) {
        if (!scope.projectId().equals(id(node.path("project_id")))) throw failure("Issue project did not match.");
        String number = id(node.path("iid"));
        return new WorkIssueLocation(new WorkIssueRef(WorkSourceType.GITLAB, origin, scope.projectId(), id(node.path("id"))), number,
                URI.create(scope.htmlUrl().toString().replaceAll("/+$", "") + "/-/issues/" + number));
    }
    private void requireIssue(WorkIssueLocation issue) {
        if (issue == null || issue.ref().type() != WorkSourceType.GITLAB || !origin.equals(issue.ref().origin())
                || !scope.projectId().equals(issue.ref().projectId())) throw failure("Issue is outside this work source.");
        page(issue.issueKey());
    }
    private String projectPath() { return "/api/v4/projects/" + scope.projectId(); }
    private String issuePath(WorkIssueLocation issue) { return projectPath() + "/issues/" + issue.issueKey(); }
    private String next(PinnedJsonResponse response, String path, int current) {
        List<String> values = response.headers().getOrDefault("x-next-page", List.of());
        if (values.size() > 1) throw failure("Ambiguous pagination.");
        String header = values.isEmpty() ? null : values.getFirst();
        String linked = null;
        var pattern = Pattern.compile("<([^>]+)>;\\s*rel=\"([^\"]+)\"");
        for (String links : response.headers().getOrDefault("link", List.of())) for (String part : links.split(",")) {
            var match = pattern.matcher(part.trim());
            if (!match.matches()) throw failure("Malformed pagination link.");
            if (!List.of(match.group(2).split(" ")).contains("next")) continue;
            if (linked != null) throw failure("Duplicate pagination link.");
            URI target = URI.create(base).resolve(match.group(1));
            if (target.getUserInfo() != null || target.getFragment() != null || target.getRawQuery() == null
                    || !origin.equals(ForgeOrigin.of(target.getScheme() + "://" + target.getRawAuthority()))
                    || !(URI.create(base).getPath() + path).equals(target.getPath())) throw failure("Pagination left project scope.");
            for (String parameter : target.getRawQuery().split("&")) if (parameter.startsWith("page=")) {
                if (linked != null) throw failure("Ambiguous page number.");
                linked = parameter.substring(5);
            }
            if (linked == null) throw failure("Pagination has no page.");
        }
        if (header != null && linked != null && !header.equals(linked)) throw failure("Pagination headers disagree.");
        String next = header == null ? linked : header;
        if (next == null) {
            if (response.body().size() >= 100) throw failure("A full page has no completion evidence.");
            return null;
        }
        if (next.isEmpty()) return null;
        if (page(next) != current + 1) throw failure("Pagination has a gap or cycle.");
        return next;
    }
    private static int page(String value) {
        if (value == null) return 1;
        try { int number = Integer.parseInt(value); if (number > 0 && value.equals(Integer.toString(number))) return number; }
        catch (NumberFormatException invalid) { /* Refuse noncanonical coordinates. */ }
        throw failure("Invalid page or issue coordinate.");
    }
    private static String id(JsonNode node) {
        if (!node.isIntegralNumber() || !node.canConvertToLong() || node.longValue() < 1) throw failure("Missing stable GitLab identity.");
        return node.asText();
    }
    private static void requireArray(JsonNode node) { if (!node.isArray()) throw failure("Expected a complete array response."); }
    private static dev.codespire.http.PinnedJsonResponse evidence(GitLabIssueClient client, String path) {
        try { return client.getEvidence(path); }
        catch (RuntimeException unavailable) { throw unavailable(AccessLost.causedBy(unavailable), unavailable); }
    }
    /** A read of one ticket or of the ticket list, where a 410 is a refusal too. */
    private static dev.codespire.http.PinnedJsonResponse ticketEvidence(GitLabIssueClient client, String path) {
        try { return client.getEvidence(path); }
        catch (RuntimeException unavailable) { throw unavailable(AccessLost.ofTickets(unavailable), unavailable); }
    }
    private static WorkSourceException unavailable(boolean accessLost, RuntimeException failure) {
        return new WorkSourceException(UNAVAILABLE, accessLost, HttpRateLimit.until(failure).orElse(null));
    }
    private static WorkSourceException failure(String reason) { return new WorkSourceException(reason); }
}
