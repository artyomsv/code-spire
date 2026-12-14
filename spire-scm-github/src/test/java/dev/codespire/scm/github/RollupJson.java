package dev.codespire.scm.github;

/** GitHub's GraphQL status rollup, as {@link GitHubRollupChecks} reads it. */
final class RollupJson {

    static final String HEAD = "b".repeat(40);

    private RollupJson() {
    }

    /** A required GitHub Actions run; a null {@code conclusion} is one still queued. */
    record Run(String name, String conclusion, boolean required, long id, long suite) {

        Run optional() {
            return new Run(name, conclusion, false, id, suite);
        }

        Run ids(long runId, long suiteId) {
            return new Run(name, conclusion, required, runId, suiteId);
        }

        String json() {
            return "{\"__typename\":\"CheckRun\",\"id\":\"TEST-" + name + "-" + id + "\",\"databaseId\":" + id + ",\"name\":\"" + name + "\",\"status\":\""
                    + (conclusion == null ? "QUEUED" : "COMPLETED") + "\",\"conclusion\":"
                    + (conclusion == null ? "null" : "\"" + conclusion + "\"") + ",\"isRequired\":" + required
                    + ",\"checkSuite\":{\"databaseId\":" + suite
                    + ",\"app\":{\"databaseId\":15368,\"slug\":\"github-actions\"}}}";
        }
    }

    static Run run(String name, String conclusion) {
        return new Run(name, conclusion, true, 1, 1);
    }

    /** A required commit status. */
    static String status(String context, String state) {
        return "{\"__typename\":\"StatusContext\",\"id\":\"TEST-status-" + context + "\",\"context\":\"" + context + "\",\"state\":\"" + state
                + "\",\"isRequired\":true}";
    }

    static String lastPage(String base, String... nodes) {
        return page(base, "{\"hasNextPage\":false,\"endCursor\":null}", nodes);
    }

    /** A page that says another follows, at the cursor {@code TEST-cursor}. */
    static String firstPage(String base, String... nodes) {
        return page(base, "{\"hasNextPage\":true,\"endCursor\":\"TEST-cursor\"}", nodes);
    }

    static String noRollup(String base) {
        return answer(base, "null");
    }

    /** The last of several pages, with the number of checks on all of them. */
    static String total(int checks, String page) {
        return page.replaceFirst("\"totalCount\":\\d+", "\"totalCount\":" + checks);
    }

    private static String page(String base, String pageInfo, String... nodes) {
        return answer(base, "{\"contexts\":{\"totalCount\":" + nodes.length + ",\"pageInfo\":" + pageInfo + ",\"nodes\":[" + String.join(",", nodes) + "]}}");
    }

    private static String answer(String base, String rollup) {
        return "{\"data\":{\"repository\":{\"pullRequest\":{\"state\":\"OPEN\",\"merged\":false,\"headRefOid\":\"" + HEAD
                + "\",\"headRefName\":\"TEST-branch\",\"baseRefName\":\"" + base + "\",\"baseRefOid\":\"" + "c".repeat(40)
                + "\"},\"object\":{\"statusCheckRollup\":" + rollup + "}}}}";
    }
}
