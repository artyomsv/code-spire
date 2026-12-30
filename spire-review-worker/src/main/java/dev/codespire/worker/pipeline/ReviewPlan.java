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
    // Only split at known entry boundaries. User text can contain headings and list markers.
    record Page(String body, List<Group> groups, List<Integer> entryStarts) {
        Page withGroups(List<Group> replacement) {
            return new Page(body, replacement, entryStarts);
        }
    }

    private List<Integer> starts;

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
        LinkedHashMap<String, Group> anchored = new LinkedHashMap<String, Group>();
        for (Finding finding : command.findings().findings()) {
            if (finding.range() == null || finding.path() == null) {
                unanchored.add(finding);
                continue;
            }
            java.util.Optional<InlineAnchor> resolved = Anchors.resolveLine(diff.files(), finding.path(), finding.range().startLine(),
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
        start(1, ReviewText.withRunMarker(summary.substring(0, header), command.runToken()) + "\n");
        if (command.assessment() != ReviewVerdict.COMMENT) {
            reserveVerdict();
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
        distribute(inline, 0, limits.inlineGroups());
        return pages;
    }

    private void distribute(List<Group> inline, int index, int ceiling) {
        for (int i = 0; i < inline.size(); i += ceiling, index++) {
            if (index == pages.size()) {
                start(index + 1, continuation(index + 1));
                finish();
            }
            pages.set(index, pages.get(index).withGroups(
                    List.copyOf(inline.subList(i, Math.min(inline.size(), i + ceiling)))));
        }
    }

    /** Repack only outstanding work. The actual refused count may already be below the prior ceiling. */
    boolean shrink(ReviewPart.Receipt state, ReviewPart.Receipt part) {
        int index = state.current - 1;
        pages.addAll(state.pages);
        Page refused = pages.get(index);
        int count = part.bodyOnly ? 0 : refused.groups().size();
        if (count > 1) {
            List<Group> pending = pages.subList(index, pages.size()).stream()
                    .flatMap(page -> page.groups().stream()).toList();
            distribute(pending, index, count / 2);
        } else if (count == 1) {
            // Zero inline budget for the remaining run. Keep each existing header and body.
            int end = pages.size();
            for (int i = index; i < end; i++) {
                Page page = pages.get(i);
                if (page.groups().isEmpty()) continue;
                start(pages.size(), page.body());
                if (page.entryStarts() != null) starts.addAll(page.entryStarts());
                if (i == 0 && command.assessment() != ReviewVerdict.COMMENT) reserveVerdict();
                int first = pages.size();
                entries("Review findings", page.groups().stream().flatMap(group -> group.findings().stream()).toList());
                finish();
                pages.set(i, pages.remove(first));
                // Overflow was numbered after the original queue, excluding the replacement.
            }
        } else if (!splitBody(index, refused)) {
            return false;
        }
        state.pages = pages;
        state.groups = pages.getFirst().groups();
        return true;
    }

    private void reserveVerdict() {
        remaining -= bytes(ReviewText.withVerdictLine("\n\n", command.assessment())) - 2;
    }

    private boolean splitBody(int index, Page page) {
        List<Integer> offsets = page.entryStarts();
        if (offsets == null || offsets.isEmpty()) return false;
        int keep = offsets.size() / 2;
        int cut = offsets.get(keep);
        // A continuation with just one entry is already minimal.
        if (index > 0 && page.body().substring(0, cut).stripTrailing().equals(continuation(index + 1).stripTrailing())) {
            return false;
        }
        pages.set(index, new Page(page.body().substring(0, cut), page.groups(), offsets.subList(0, keep)));
        // Insert immediately after the refusal. The next page may begin halfway through
        // the very entry moved here. No later part has been sent yet.
        List<Page> tail = new ArrayList<>(pages.subList(index + 1, pages.size()));
        pages.subList(index + 1, pages.size()).clear();
        nextBody();
        for (int i = keep; i < offsets.size(); i++) {
            int end = i + 1 == offsets.size() ? page.body().length() : offsets.get(i + 1);
            appendEntry(page.body().substring(offsets.get(i), end));
        }
        finish();
        for (int i = 0; i < tail.size(); i++) renumber(tail.get(i), index + 2 + i);
        return true;
    }

    private void nextBody() {
        start(pages.size() + 1, continuation(pages.size() + 1));
    }

    private void renumber(Page old, int previous) {
        int first = pages.size();
        nextBody();
        int from = continuation(previous).length();
        for (int offset : old.entryStarts() == null ? List.<Integer>of() : old.entryStarts()) {
            split(old.body().substring(from, offset));
            starts.add(body.length());
            from = offset;
        }
        split(old.body().substring(from));
        finish();
        pages.set(first, pages.get(first).withGroups(old.groups()));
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
            String title = "\n\n" + heading + ":\n";
            String escaped = MarkdownHtmlEscape.outsideCode(line);
            if (bytes(escaped) + bytes(title) + bytes(continuation(number + 1)) > limits.bodyBytes()) {
                oversized(first ? title + line : line, finding.suggestion());
                first = false;
                continue;
            }
            line = escaped;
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
            appendEntry(first ? title + line : line);
            first = false;
        }
    }

    private void oversized(String entry, String suggestion) {
        String suffix = "\n```\n" + suggestion + "\n```\n";
        if (suggestion == null || suggestion.isBlank() || !entry.endsWith(suffix)) {
            appendEntry(entry.replace("<", "&lt;"));
            return;
        }
        appendEntry(entry.substring(0, entry.length() - suffix.length()).replace("<", "&lt;"));
        int budget = limits.bodyBytes() - bytes(continuation(Integer.MAX_VALUE));
        for (String block : SuggestionPages.blocks(suggestion, budget)) {
            finish();
            next();
            appendEntry(block);
        }
    }

    private void appendEntry(String entry) {
        if (remaining == 0) {
            finish();
            next();
        }
        starts.add(body.length());
        split(entry);
    }

    private void start(int part, String prefix) {
        starts = new ArrayList<>();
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
        return ReviewText.withRunMarker(header, command.runToken(), part) + "\n\n";
    }

    private void finish() {
        pages.add(new Page(body.toString(), List.of(), List.copyOf(starts)));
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
