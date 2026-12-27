package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.contract.scm.RepoRef;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The Actions workflow files of a commit, all in one GraphQL request: {@code .github/workflows}, whose subfolders
 * GitHub does not run. A commit without the folder answers a null object, which is no files. A file whose text GitHub
 * leaves out (binary, or too large) is skipped: a name in it is then not found, never wrongly found.
 */
final class GitHubWorkflowFiles {

    private static final String FOLDER = ":.github/workflows";
    private static final String QUERY = """
            query($owner: String!, $name: String!, $folder: String!) {
              repository(owner: $owner, name: $name) {
                object(expression: $folder) {
                  ... on Tree { entries { object { ... on Blob { text } } } }
                }
              }
            }""";

    private GitHubWorkflowFiles() {
    }

    static List<String> read(GitHubClient client, RepoRef repo, String commit) {
        JsonNode folder = client.postGraphQl(QUERY, Map.of("owner", repo.workspace(), "name", repo.slug(),
                "folder", commit + FOLDER)).path("repository").path("object");
        List<String> files = new ArrayList<>();
        for (JsonNode entry : folder.path("entries")) {
            JsonNode text = entry.path("object").path("text");
            if (text.isTextual()) files.add(text.asText());
        }
        return files;
    }
}
