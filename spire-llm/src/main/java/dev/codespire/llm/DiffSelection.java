package dev.codespire.llm;

import dev.codespire.contract.scm.FilePatch;
import dev.codespire.diff.DiffRenderer;
import dev.codespire.diff.TokenBudget;

import java.util.ArrayList;
import java.util.List;

/**
 * A REVIEW diff cut to its budget at file boundaries, and the files the model will not fully see.
 *
 * <p>Files are packed in diff order, except that a large document ({@link DocFiles#isLateDoc}) is packed after every
 * other file, so a long Markdown diff that git's path order puts first does not push code out. A file that does not
 * fit in what is left is skipped, and later smaller files still go in, so one huge lock file does not hide every file
 * after it. The files that go in are sent in diff order, and {@link #omittedFiles} is in diff order; the prompt's note
 * names the left-out files in diff order too, except that a file shown only in part beyond the note's cap of
 * {@link #LISTED_PATHS} takes its first slot. Only when no
 * whole file fits is the first file in packing order clipped inside, at a line boundary, as {@link TokenBudget#clip}
 * always did; it is named as omitted too, since the model saw only its start.
 *
 * <p>When a file is left out, the text ends with a note naming the files the model has not seen
 * ({@link #OMITTED_HEADING}), so it does not report a change as missing from them (PR B design, part 5). The note
 * takes room from the files, so the whole text still fits the budget. When nothing is left out, the text is the
 * rendered diff, byte for byte.
 *
 * @param text         the rendered diff to send
 * @param omittedFiles the paths skipped or clipped, in diff order
 */
public record DiffSelection(String text, List<String> omittedFiles) {

    /** The heading of the note that names the files left out. */
    static final String OMITTED_HEADING = "## Changed files not shown (over the diff budget)";

    /** The note lists at most this many paths and counts the rest, so a huge pull request cannot fill the budget. */
    static final int LISTED_PATHS = 50;

    /** {@link Packed#clipped} when no file was clipped. */
    private static final int NOT_CLIPPED = -1;

    public DiffSelection {
        omittedFiles = List.copyOf(omittedFiles);
    }

    public static DiffSelection byFile(List<FilePatch> patches, int budget) {
        List<Rendered> files = new ArrayList<>();
        for (FilePatch patch : patches) {
            String text = DiffRenderer.render(List.of(patch));
            if (!text.isEmpty()) { // a binary file renders nothing, so there is nothing to send or to miss
                files.add(new Rendered(files.size(), displayPath(patch), text, TokenBudget.estimateTokens(text)));
            }
        }
        List<Rendered> order = packingOrder(files);
        Packed packed = pack(files, order, budget);
        if (packed.omitted().isEmpty()) {
            return new DiffSelection(packed.text(), packed.omitted());
        }
        // Room for the note: pack again with its estimate held back, and again when the smaller budget left out more
        // names than that room holds. The room only grows, so this ends; and estimateTokens(a + b) is at most
        // estimateTokens(a) + estimateTokens(b), so files and note together stay within the budget.
        int reserve = TokenBudget.estimateTokens(omittedNote(packed));
        while (reserve < budget) {
            Packed smaller = pack(files, order, budget - reserve);
            String note = omittedNote(smaller);
            int cost = TokenBudget.estimateTokens(note);
            if (cost > reserve) {
                reserve = cost;
                continue;
            }
            // A remainder smaller than the clip marker still gets the whole marker (TokenBudget.clip), so the sum is
            // checked; a larger reserve only shrinks the remainder, so the files alone are sent instead.
            String text = smaller.text() + note;
            if (TokenBudget.estimateTokens(text) > budget) {
                break;
            }
            return new DiffSelection(text, smaller.omitted());
        }
        return new DiffSelection(packed.text(), packed.omitted()); // no room even for the note: the files alone
    }

    /** The path the rendered diff shows for a file, as {@link DiffRenderer} names it. */
    static String displayPath(FilePatch patch) {
        return patch.newPath() != null ? patch.newPath() : patch.oldPath();
    }

    /**
     * One file's rendered diff and the path it is named by.
     *
     * @param index  the file's place in diff order, among the files that render
     * @param tokens the estimated tokens of {@code text}
     */
    private record Rendered(int index, String path, String text, int tokens) {
    }

    /**
     * The files packed into a budget.
     *
     * @param clipped the place in {@code omitted} of the file whose start is the text, when no whole file fit, or
     *                {@link #NOT_CLIPPED}
     */
    private record Packed(String text, List<String> omitted, int clipped) {
    }

    /** The order files are packed in: diff order, with every large document moved to the end, in diff order. */
    private static List<Rendered> packingOrder(List<Rendered> files) {
        List<Rendered> order = new ArrayList<>();
        List<Rendered> late = new ArrayList<>();
        for (Rendered file : files) {
            List<Rendered> into = DocFiles.isLateDoc(file.path(), file.tokens()) ? late : order;
            into.add(file);
        }
        order.addAll(late);
        return order;
    }

    /** Fills the budget greedily in packing order, then sends the kept files and names the rest in diff order. */
    private static Packed pack(List<Rendered> files, List<Rendered> order, int budget) {
        boolean[] kept = new boolean[files.size()];
        long used = 0;
        for (Rendered file : order) {
            if (used + file.tokens() <= budget) {
                kept[file.index()] = true;
                used += file.tokens();
            }
        }
        StringBuilder text = new StringBuilder();
        List<String> omitted = new ArrayList<>();
        for (Rendered file : files) {
            if (kept[file.index()]) {
                text.append(file.text());
            } else {
                omitted.add(file.path());
            }
        }
        if (!text.isEmpty() || order.isEmpty()) {
            return new Packed(text.toString(), omitted, NOT_CLIPPED);
        }
        // Nothing fit, so every file is omitted and the first in packing order sits at its diff index in the list.
        Rendered first = order.get(0);
        return new Packed(TokenBudget.clip(first.text(), budget), omitted, first.index());
    }

    /** The note after the files: the paths left out, the clipped one marked when the model saw its start. */
    private static String omittedNote(Packed packed) {
        List<String> omitted = packed.omitted();
        StringBuilder note = new StringBuilder("\n\n").append(OMITTED_HEADING).append("\n\n");
        List<Integer> listed = listedIndexes(omitted.size(), packed.clipped());
        for (int i : listed) {
            note.append("- ").append(omitted.get(i));
            if (i == packed.clipped()) {
                note.append(" (shown only in part)");
            }
            note.append('\n');
        }
        if (omitted.size() > listed.size()) {
            note.append("- and ").append(omitted.size() - listed.size()).append(" more\n");
        }
        note.append("\nThese files are changed by this pull request, but you have not seen their changes. Do not claim")
                .append(" that a change is missing from them or was not propagated to them, or that a caller,")
                .append(" implementation or any other code you cannot see was not updated.");
        return note.toString();
    }

    /**
     * The omitted files the note names, at most {@link #LISTED_PATHS}, in diff order. The file shown only in part is
     * always named: packed last, large documents can precede it by more than the cap (review of PR #513), so it then
     * takes the first place and the rest fill the cap.
     */
    private static List<Integer> listedIndexes(int omitted, int clipped) {
        List<Integer> listed = new ArrayList<>();
        if (clipped >= LISTED_PATHS) {
            listed.add(clipped);
        }
        for (int i = 0; i < omitted && listed.size() < LISTED_PATHS; i++) {
            listed.add(i);
        }
        return listed;
    }
}
