package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.regex.Pattern;

/** Bind a workflow to the current run attempt. Never consult a moving branch or the default workflow. */
record GitHubRunDefinition(GitHubClient client, String base, String head) {
    private static final Pattern PATH = Pattern.compile("[.]github/workflows/[a-zA-Z0-9_.-]{1,200}[.]ya?ml");
    private static final Pattern SHA = Pattern.compile("[a-f0-9]{40}");

    String read(String run, int attempt) {
        JsonNode meta = client.getIdentityJson(base + "/actions/runs/" + run);
        String path = meta.path("path").asText("");
        if (!PATH.matcher(path).matches() || !SHA.matcher(head).matches()
                || !meta.path("id").isIntegralNumber() || !run.equals(meta.path("id").asText()) || !meta.path("run_attempt").isIntegralNumber()
                || !Integer.toString(attempt).equals(meta.path("run_attempt").asText())
                || !head.equals(meta.path("head_sha").textValue())
                || !base.equalsIgnoreCase("/repos/" + meta.path("repository").path("full_name").textValue())) return null;
        String event = meta.path("event").asText("");
        if ("push".equals(event)) return file(path, head);
        // pull_request executes on a synthetic merge. Require byte-identical definitions on both parents.
        JsonNode pulls = meta.path("pull_requests");
        if (!"pull_request".equals(event) || !pulls.isArray() || pulls.size() != 1
                || !head.equals(pulls.path(0).path("head").path("sha").textValue())) return null;
        String parent = pulls.path(0).path("base").path("sha").asText("");
        if (!SHA.matcher(parent).matches()) return null;
        String reviewed = file(path, head);
        return reviewed != null && reviewed.equals(file(path, parent)) ? reviewed : null;
    }

    private String file(String path, String sha) {
        JsonNode file = client.getIdentityJson(base + "/contents/" + path + "?ref=" + sha);
        String content = file.path("content").asText("");
        if (!path.equals(file.path("path").textValue()) || !"file".equals(file.path("type").textValue())
                || !"base64".equals(file.path("encoding").textValue())
                || content.length() > 2 * GitHubWorkflowSummary.LIMIT) return null;
        byte[] bytes = Base64.getDecoder().decode(content.replace("\n", ""));
        if (bytes.length > GitHubWorkflowSummary.LIMIT || bytes.length != file.path("size").asInt(-1)) return null;
        String yaml = new String(bytes, StandardCharsets.UTF_8);
        return yaml.contains("\uFFFD") ? null : yaml;
    }
}
