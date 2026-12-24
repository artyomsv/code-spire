package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.port.CommentSink.ReviewLimits;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.InlineAnchor;
import dev.codespire.diff.Anchors;
import dev.codespire.worker.pipeline.NativeReviewPost.Rendering;
import dev.codespire.worker.pipeline.ReviewPart.Group;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;

/** Pack rendered entries before the adapter's last-resort clip. Page numbers are permanent remote identities. */
final class ReviewPlan {
    record Page(String body, List<Group> groups) {}

    private final PostComments command;
    private final Rendering rendering;
    private final ReviewLimits limits;
    private final List<Page> pages = new ArrayList<>();
    private int number;
    private StringBuilder body;
    private int remaining;

    ReviewPlan(PostComments command, Rendering rendering, ReviewLimits limits) {
        this.command = command;
        this.rendering = rendering;
        this.limits = limits;
    }

    static List<Group> resolve(PostComments command, Diff diff, List<Finding> unanchored) {
        var anchored = new LinkedHashMap<String, Group>();
        for (Finding finding : command.findings().findings()) {
            if (finding.range() == null || finding.path() == null) {
                unanchored.add(finding);
                continue;
            }
            var resolved = Anchors.resolveLine(diff.files(), finding.path(), finding.range().startLine(),
                    finding.range().endLine());
            if (resolved.isEmpty()) {
                unanchored.add(finding);
            } else {
                InlineAnchor anchor = resolved.orElseThrow();
                anchored.computeIfAbsent(anchor.anchorKey(), key -> new Group(anchor, new ArrayList<>()))
                        .findings().add(finding);
            }
        }
        return new ArrayList<>(anchored.values());
    }

    List<Page> plan(List<Group> groups, List<Finding> unanchored) {
        groups.sort(Comparator.comparing(group -> group.findings().stream()
                .map(Finding::severity).min(Comparator.naturalOrder()).orElseThrow()));
        String summary = rendering.summary().render(List.of(), List.of());
        int header = summary.indexOf('\n');
        start(1, NativeReviewPost.withRunMarker(summary.substring(0, header), command.runToken()) + "\n");
        if (command.assessment() != ReviewVerdict.COMMENT) {
            remaining -= bytes(NativeReviewPost.withVerdictLine("\n\n", command.assessment())) - 2;
        }
        String text = summary.substring(header + 1);
        if (bytes(text) <= remaining) append(text);
        else split(text.replace("<", "&lt;"));

        List<Group> inline = new ArrayList<>();
        for (Group group : groups) {
            if (bytes(inline(group, rendering)) <= limits.bodyBytes()) inline.add(group);
            else entries("Too large to post inline", group.findings());
        }
        entries("Not anchorable to the diff (cited lines not in the change)", unanchored);
        finish();
        for (int i = 0; i < inline.size(); i += limits.inlineGroups()) {
            int index = i / limits.inlineGroups();
            if (index == pages.size()) {
                next();
                finish();
            }
            pages.set(index, new Page(pages.get(index).body(),
                    List.copyOf(inline.subList(i, Math.min(inline.size(), i + limits.inlineGroups())))));
        }
        return pages;
    }

    /** The accepted body stays intact. Only append failed entries and allocate fresh numbers after the plan. */
    List<Page> update(String accepted, List<Finding> failed, int lastPlanned) {
        start(lastPlanned, accepted);
        entries("Could not be posted inline (SCM error)", failed);
        finish();
        return pages;
    }

    static String inline(Group group, Rendering rendering) {
        return MarkdownHtmlEscape.outsideCode(String.join(NativeReviewPost.FINDING_SEPARATOR,
                group.findings().stream().map(rendering.inline()).toList()));
    }

    static int bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8).length;
    }

    private void entries(String heading, List<Finding> findings) {
        boolean first = true;
        for (Finding finding : findings) {
            String place = finding.path() == null ? "" : DroppedFindingsNote.codeSpan(finding.path()
                    + (finding.range() == null ? "" : ":" + finding.range().startLine())) + " — ";
            String line = "- " + place
                    + rendering.inline().apply(finding) + "\n";
            // A code span or fence may cross a page break. Escape markup independently of that context.
            line = line.replace("<", "&lt;");
            String title = "\n\n" + heading + ":\n";
            int entryBytes = bytes(line);
            int titleBytes = bytes(title);
            // Move a whole entry if a fresh body can hold it. For larger text use the space here too.
            if (entryBytes + (first ? titleBytes : 0) > remaining
                    && (remaining < titleBytes + 4
                        || entryBytes + titleBytes + bytes(continuation(number + 1)) <= limits.bodyBytes())) {
                finish();
                next();
                first = true;
            }
            if (first) append(title);
            split(line);
            first = false;
        }
    }

    private void start(int part, String prefix) {
        number = part;
        body = new StringBuilder(prefix);
        remaining = limits.bodyBytes() - bytes(prefix);
        if (remaining < 0) throw new IllegalStateException("Review header exceeds body limit");
    }

    private void next() {
        start(number + 1, continuation(number + 1));
    }

    private String continuation(int part) {
        String header = "### Code Spire review continued (" + part + ")";
        return NativeReviewPost.withRunMarker(header, command.runToken(), part) + "\n\n";
    }

    private void finish() {
        pages.add(new Page(body.toString(), List.of()));
    }

    private void append(String text) {
        remaining -= bytes(text);
        if (remaining < 0) throw new IllegalStateException("Review entry exceeds body limit");
        body.append(text);
    }

    /** Cut only oversized text, between code points and outside the escape we generate. */
    private void split(String text) {
        int start = 0;
        for (int i = 0; i < text.length();) {
            int cp = text.codePointAt(i);
            boolean escape = text.startsWith("&lt;", i);
            int width = escape ? 4 : cp < 128 ? 1 : cp < 2048 ? 2 : cp < 65536 ? 3 : 4;
            if (width > remaining) {
                body.append(text, start, i);
                finish();
                next();
                start = i;
                if (width > remaining) throw new IllegalStateException("No room for review text");
            }
            remaining -= width;
            i += escape ? 4 : Character.charCount(cp);
        }
        body.append(text, start, text.length());
    }
}
