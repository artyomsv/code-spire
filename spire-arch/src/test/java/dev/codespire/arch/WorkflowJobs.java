package dev.codespire.arch;

import java.util.ArrayList;
import java.util.List;

/** Reads one job of a GitHub Actions workflow as lines, without a YAML parser. */
final class WorkflowJobs {

    private WorkflowJobs() {
    }

    /**
     * The lines of the job {@code name} under {@code jobs:}: from its two-space-indented key to the
     * next key at that indent. Fails when the workflow has no such job.
     */
    static List<String> job(String workflow, String name) {
        List<String> lines = workflow.replace("\r\n", "\n").lines().toList();
        int start = lines.indexOf("  " + name + ":");
        if (start < 0) {
            throw new AssertionError("the workflow has no job `" + name + "`");
        }
        List<String> out = new ArrayList<>();
        for (int i = start + 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.matches("^ {2}[A-Za-z0-9_-]+:.*$") || line.matches("^\\S.*$")) {
                break;
            }
            out.add(line);
        }
        return out;
    }

    /** The first line holding {@code text}, or -1. */
    static int indexOf(List<String> lines, String text) {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).contains(text)) {
                return i;
            }
        }
        return -1;
    }
}
