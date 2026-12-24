package dev.codespire.worksource.github;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.context.github.GitHubIssueClient;
import dev.codespire.context.github.GitHubIssueConfig;
import dev.codespire.contract.scm.ForgeOrigin;
import dev.codespire.http.AccessLost;
import dev.codespire.http.PinnedJsonResponse;
import dev.codespire.worksource.*;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Scoped issue reads and label audit. Profile selection belongs to the orchestrator. */
public final class GitHubWorkSource implements WorkSource {
    private static final Pattern PART = Pattern.compile("(?!\\.{1,2}$)[A-Za-z0-9._-]+");
    private static final Pattern LINK = Pattern.compile("<([^>]+)>;\\s*rel=\"([^\"]+)\"");
    private final GitHubIssueClient read;
    private final GitHubWorkWriter write;
    private final URI api;
    private final Scope scope;
    private final String origin;

    public record Scope(String projectId, String name, URI htmlUrl) {}

    public GitHubWorkSource(GitHubIssueConfig config, ObjectMapper mapper, String projectId, String name) {
        this.read = new GitHubIssueClient(config, mapper);
        this.api = URI.create(config.baseUrl().replaceAll("/$", ""));
        this.origin = ForgeOrigin.of(config.baseUrl());
        this.scope = resolveScope(read, name);
        if (!scope.projectId().equals(projectId)) throw unavailable("The repository identity changed; repair the work source.");
        this.write = new GitHubWorkWriter(config, mapper, scope.name());
    }

    public static Scope resolveScope(GitHubIssueConfig config, ObjectMapper mapper, String name) {
        return resolveScope(new GitHubIssueClient(config, mapper), name);
    }

    private static Scope resolveScope(GitHubIssueClient read, String name) {
        if (name == null) throw unavailable("Select a GitHub owner/repository scope.");
        String[] parts = name.split("/", -1);
        if (parts.length != 2 || !PART.matcher(parts[0]).matches() || !PART.matcher(parts[1]).matches())
            throw unavailable("Select a GitHub owner/repository scope.");
        try {
            JsonNode repository = read.getEvidence("/repos/" + name).body();
            if (!name.equalsIgnoreCase(repository.path("full_name").asText())) throw unavailable("Repository scope did not match.");
            return new Scope(id(repository.path("id")), name, httpUri(repository.path("html_url").asText()));
        } catch (RuntimeException failure) { throw unavailable("GitHub repository metadata is unavailable; check the selected account and scope.", failure); }
    }

    @Override public Set<Capability> capabilities() {
        return Set.of(Capability.CANDIDATES, Capability.LABEL_AUDIT, Capability.COMMENT, Capability.TRANSITION);
    }
    @Override public String capabilityDetail() { return "Polling and authenticated issue webhooks are supported."; }

    @Override public WorkPage<WorkIssueLocation> candidates(String cursor) {
        var page = listedIssues(cursor);
        return new WorkPage<>(page.items().stream().map(ListedIssue::issue).toList(), page.nextCursor());
    }

    @Override public WorkPage<ListedIssue> listedIssues(String cursor) {
        String path = "/repos/" + scope.name() + "/issues";
        int page = page(cursor);
        try {
            PinnedJsonResponse response = read.getEvidence(path + "?state=open&sort=created&direction=asc&per_page=100&page=" + page);
            var candidates = GitHubListedIssues.parse(response.body(), this::location);
            String numericPath = "/repositories/" + scope.projectId() + "/issues";
            return new WorkPage<>(candidates, next(response, Set.of(path, numericPath), page));
        } catch (WorkSourceException safe) {
            throw safe; // a fixed reason from this adapter, so the scanner's warning tells pagination from access
        } catch (RuntimeException failure) {
            throw new WorkSourceException("GitHub issue candidates could not be read completely.", AccessLost.ofTickets(failure));
        }
    }

    @Override public WorkIssueLocation resolve(String issueKey) {
        if (issueKey == null || !issueKey.matches("[1-9][0-9]*")) throw unavailable("Enter an issue number in this source.");
        JsonNode node;
        try { node = read.getEvidence("/repos/" + scope.name() + "/issues/" + issueKey).body(); }
        catch (RuntimeException failure) {
            throw new WorkSourceException("The GitHub issue is unavailable; check the selected account and scope.", AccessLost.ofTickets(failure));
        }
        if (node.has("pull_request")) throw unavailable("An artifact must be a tracker ticket, not a pull request.");
        WorkIssueLocation found = location(node);
        if (!issueKey.equals(found.issueKey())) throw unavailable("The resolved issue number changed.");
        return found;
    }

    @Override public Fetch fetch(WorkIssueLocation issue) {
        try {
            requireIssue(issue);
            JsonNode response = read.getEvidence(issuePath(issue)).body();
            if (response.has("pull_request")) return new Fetch.Unavailable("The selected coordinate is a pull request, not a work ticket.");
            WorkIssueLocation found = location(response);
            if (!found.ref().equals(issue.ref())) return new Fetch.Unavailable("The issue identity or repository changed; explicit repair is required.");
            JsonNode labels = response.path("labels");
            if (!labels.isArray()) return new Fetch.Unavailable("Current issue labels could not be established.");
            Set<String> current = new HashSet<>();
            for (JsonNode label : labels) {
                String name = label.isTextual() ? label.asText() : label.path("name").asText("");
                if (name.isBlank()) return new Fetch.Unavailable("The current label response is malformed.");
                current.add(name);
            }
            return new Fetch.Found(new WorkTicket(found, response.path("title").asText(""), response.path("body").asText(""),
                    response.path("state").asText(""), current, TrackerTime.parse(response.path("updated_at").asText(""))));
        } catch (RuntimeException failure) {
            // A 404 can hide a private issue; a 410 can mean disabled issues. Neither proves deletion.
            return new Fetch.Unavailable("GitHub ticket is unavailable or no longer matches this source; check account access and scope.",
                    AccessLost.ofTickets(failure));
        }
    }

    @Override public WorkPage<LabelEvent> labelEvents(WorkIssueLocation issue, String cursor) {
        requireIssue(issue);
        String path = issuePath(issue) + "/timeline";
        int page = page(cursor);
        try {
            PinnedJsonResponse response = read.getEvidence(path + "?per_page=100&page=" + page);
            if (!response.body().isArray()) throw unavailable("Malformed timeline.");
            List<LabelEvent> events = new ArrayList<>();
            for (JsonNode event : response.body()) {
                String kind = event.path("event").asText();
                if (!kind.equals("labeled") && !kind.equals("unlabeled")) continue;
                String label = event.path("label").path("name").asText("");
                if (label.isBlank()) throw unavailable("A label event has no label.");
                String actor = event.path("actor").isNull() || event.path("actor").isMissingNode()
                        ? null : id(event.path("actor").path("id"));
                events.add(new LabelEvent(id(event.path("id")), issue.ref(), label,
                        kind.equals("labeled") ? LabelEvent.Action.ADD : LabelEvent.Action.REMOVE, actor,
                        Instant.parse(event.path("created_at").asText()), null, LabelEvent.Origin.AUDIT_TRAIL));
            }
            return new WorkPage<>(events, next(response, Set.of(path), page));
        } catch (RuntimeException failure) { throw unavailable("GitHub label audit is incomplete or unavailable; current appliers cannot be established."); }
    }

    @Override public String comment(WorkIssueLocation issue, String text, String effectId) {
        String found = WorkSourceException.beforeWrite(() -> findComment(issue,text,effectId));
        if (found != null) return found;
        return write.comment(issue.issueKey(), text, effectId);
    }
    /** GitHub has no comment that only some readers of the issue or of the pull request can read, so it is not asked. */
    @Override public String reply(WorkIssueLocation issue, Reply reply) { return comment(issue, reply.text(), reply.effectId()); }
    @Override public String findComment(WorkIssueLocation issue, String text, String effectId) {
        try { return findCommentBody(issue,text,effectId); }
        catch (RuntimeException failure) { throw unavailable("GitHub comment recovery is unavailable; check the selected account and scope.", failure); }
    }
    private String findCommentBody(WorkIssueLocation issue, String text, String effectId) {
        requireWritableIssue(issue);
        String body = WorkEffectMarker.body(text,effectId), cursor = null;
        String path = issuePath(issue) + "/comments";
        for (int pages = 0; pages < 20; pages++) {
            int page = page(cursor);
            PinnedJsonResponse response = read.getEvidence(path + "?per_page=100&page=" + page);
            if (!response.body().isArray()) throw unavailable("Comment recovery is incomplete.");
            for (JsonNode comment : response.body()) if (body.equals(comment.path("body").asText())) return id(comment.path("id"));
            cursor = next(response, Set.of(path), page);
            if (cursor == null) return null;
        }
        throw unavailable("Comment recovery exceeded its page bound.");
    }
    @Override public boolean transitionApplied(WorkIssueLocation issue, String transitionId, String effectId) {
        WorkEffectMarker.of(effectId);
        if (!Set.of("open","closed").contains(transitionId)) throw unavailable("GitHub supports only open/closed transitions.");
        Fetch current = fetch(issue);
        if (!(current instanceof Fetch.Found found)) throw new WorkSourceException("The issue could not be refreshed.", current.accessLost());
        return transitionId.equals(found.ticket().trackerStatus());
    }
    @Override public void transition(WorkIssueLocation issue, String transitionId, String effectId) {
        boolean applied = WorkSourceException.beforeWrite(() -> transitionApplied(issue,transitionId,effectId));
        if (applied) return;
        write.transition(issue.issueKey(), issue.ref().issueId(), transitionId);
    }

    private void requireWritableIssue(WorkIssueLocation issue) {
        Fetch current = fetch(issue);
        if (!(current instanceof Fetch.Found))
            throw new WorkSourceException("The ticket identity could not be refreshed; no tracker write was sent.", current.accessLost());
    }

    private WorkIssueLocation location(JsonNode issue) {
        if (!(api + "/repos/" + scope.name()).equals(issue.path("repository_url").asText())) throw unavailable("Issue repository scope did not match.");
        String number = id(issue.path("number"));
        WorkIssueRef ref = new WorkIssueRef(WorkSourceType.GITHUB, origin, scope.projectId(), id(issue.path("id")));
        return new WorkIssueLocation(ref, number, URI.create(scope.htmlUrl().toString().replaceAll("/$", "") + "/issues/" + number));
    }

    private void requireIssue(WorkIssueLocation issue) {
        if (issue == null || issue.ref() == null || issue.issueKey() == null || issue.ref().type() != WorkSourceType.GITHUB
                || !origin.equals(issue.ref().origin()) || !scope.projectId().equals(issue.ref().projectId()))
            throw unavailable("The issue is outside this work source.");
        page(issue.issueKey()); // canonical positive decimal path component; never caller-supplied URL text
    }

    private String issuePath(WorkIssueLocation issue) { return "/repos/" + scope.name() + "/issues/" + issue.issueKey(); }

    private String next(PinnedJsonResponse response, Set<String> allowedPaths, int current) {
        List<String> headers = response.headers().getOrDefault("link", List.of());
        String found = null;
        for (String header : headers) for (String part : linkValues(header)) {
            if (part.isBlank()) continue; // RFC 9110 section 5.6.1: a list may hold empty elements
            Matcher link = LINK.matcher(part.strip());
            if (!link.matches()) throw unavailable("Malformed pagination link.");
            if (!List.of(link.group(2).split(" ")).contains("next")) continue;
            if (found != null) throw unavailable("Ambiguous pagination link.");
            URI target = api.resolve(link.group(1));
            if (!origin.equals(ForgeOrigin.of(target.getScheme() + "://" + target.getRawAuthority())) || target.getUserInfo() != null || target.getFragment() != null
                    || allowedPaths.stream().noneMatch(path -> inScope(target.getRawPath(), path)))
                throw unavailable("Pagination left the registered scope.");
            String nextPage = null;
            if (target.getRawQuery() != null) for (String parameter : target.getRawQuery().split("&")) {
                String key = parameter.split("=", 2)[0];
                if (!URLDecoder.decode(key, StandardCharsets.UTF_8).equals("page")) continue;
                if (nextPage != null || !parameter.startsWith("page=")) throw unavailable("Ambiguous page number.");
                nextPage = parameter.substring(5);
            }
            if (nextPage == null || page(nextPage) != current + 1) throw unavailable("Pagination contains a gap or cycle.");
            found = nextPage;
        }
        return found;
    }

    /**
     * The endpoint path must match exactly; only the configured API root before it may spell an unreserved
     * character percent-encoded or not (RFC 3986 section 6.2.2.2), as the decoded comparison used to allow.
     */
    private boolean inScope(String rawTarget, String endpoint) {
        if (!rawTarget.endsWith(endpoint)) return false;
        String prefix = rawTarget.substring(0, rawTarget.length() - endpoint.length());
        return sameRoot(prefix, api.getRawPath());
    }

    /** Two raw API roots name the same path once both are ASCII and their unreserved escapes are decoded. */
    static boolean sameRoot(String linked, String configured) {
        return normalizeUnreserved(asciiPath(linked)).equals(normalizeUnreserved(asciiPath(configured)));
    }

    /** Percent-encodes every non-ASCII character as its UTF-8 bytes, as URI.toASCIIString does; ASCII stays as it is. */
    static String asciiPath(String raw) {
        StringBuilder out = new StringBuilder(raw.length());
        raw.codePoints().forEach(codePoint -> {
            if (codePoint < 128) { out.append((char) codePoint); return; }
            for (byte b : new String(Character.toChars(codePoint)).getBytes(java.nio.charset.StandardCharsets.UTF_8))
                out.append('%').append(String.format(java.util.Locale.ROOT, "%02X", b & 0xFF));
        });
        return out.toString();
    }

    /** Decodes percent-encoded unreserved characters and upper-cases the hex digits of every other escape. */
    static String normalizeUnreserved(String raw) {
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '%' && i + 2 < raw.length()
                    && Character.digit(raw.charAt(i + 1), 16) >= 0 && Character.digit(raw.charAt(i + 2), 16) >= 0) {
                char decoded = (char) Integer.parseInt(raw.substring(i + 1, i + 3), 16);
                if (Character.isLetterOrDigit(decoded) && decoded < 128 || "-._~".indexOf(decoded) >= 0) out.append(decoded);
                else out.append('%').append(raw.substring(i + 1, i + 3).toUpperCase(java.util.Locale.ROOT));
                i += 2;
            } else out.append(c);
        }
        return out.toString();
    }

    /** Splits a Link header at the commas between its values, never inside a URI or a quoted parameter. */
    static List<String> linkValues(String header) {
        List<String> values = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inUri = false;
        boolean inQuotes = false;
        for (int i = 0; i < header.length(); i++) {
            char c = header.charAt(i);
            if (inQuotes) { if (c == '"') inQuotes = false; }
            else if (inUri) { if (c == '>') inUri = false; }
            else if (c == '<') inUri = true;
            else if (c == '"') inQuotes = true;
            else if (c == ',') { values.add(current.toString()); current.setLength(0); continue; }
            current.append(c);
        }
        values.add(current.toString());
        return values;
    }

    private static int page(String cursor) {
        if (cursor == null) return 1;
        try {
            int page = Integer.parseInt(cursor);
            if (page < 1 || !Integer.toString(page).equals(cursor)) throw unavailable("Invalid issue/page coordinate.");
            return page;
        } catch (NumberFormatException failure) { throw unavailable("Invalid issue/page coordinate."); }
    }
    private static String id(JsonNode value) {
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 1) throw unavailable("Missing stable GitHub identity.");
        return value.asText();
    }
    private static URI httpUri(String value) {
        URI uri = URI.create(value);
        if ((!"https".equals(uri.getScheme()) && !"http".equals(uri.getScheme())) || uri.getHost() == null
                || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) throw unavailable("Invalid tracker URL.");
        return uri;
    }
    private static WorkSourceException unavailable(String reason) { return new WorkSourceException(reason); }
    private static WorkSourceException unavailable(String reason, RuntimeException cause) { return new WorkSourceException(reason, accessLost(cause)); }
    private static boolean accessLost(RuntimeException cause) {
        return cause instanceof WorkSourceException safe ? safe.accessLost() : AccessLost.causedBy(cause);
    }
}
