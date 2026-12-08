package dev.codespire.llm;

import dev.codespire.contract.scm.FilePatch;
import dev.codespire.diff.DiffRenderer;
import dev.codespire.diff.TokenBudget;

import java.util.ArrayList;
import java.util.List;

/**
 * A REVIEW diff cut to its budget at file boundaries, and the files the model will not fully see.
 *
 * <p>Files keep their order. A file that does not fit in what is left is skipped, and later smaller files still go
 * in, so one huge lock file does not hide every file after it. Only when no whole file fits is the first file clipped
 * inside, at a line boundary, as {@link TokenBudget#clip} always did; it is named as omitted too, since the model saw
 * only its start.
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

    public DiffSelection {
        omittedFiles = List.copyOf(omittedFiles);
    }

    public static DiffSelection byFile(List<FilePatch> patches, int budget) {
        List<Rendered> files = new ArrayList<>();
        for (FilePatch patch : patches) {
            String text = DiffRenderer.render(List.of(patch));
            if (!text.isEmpty()) { // a binary file renders nothing, so there is nothing to send or to miss
                files.add(new Rendered(displayPath(patch), text));
            }
        }
        Packed packed = pack(files, budget);
        if (packed.omitted().isEmpty()) {
            return new DiffSelection(packed.text(), packed.omitted());
        }
        // Room for the note: pack again with its estimate held back, and again when the smaller budget left out more
        // names than that room holds. The room only grows, so this ends; and estimateTokens(a + b) is at most
        // estimateTokens(a) + estimateTokens(b), so files and note together stay within the budget.
        int reserve = TokenBudget.estimateTokens(omittedNote(packed));
        while (reserve < budget) {
            Packed smaller = pack(files, budget - reserve);
            String note = omittedNote(smaller);
            int cost = TokenBudget.estimateTokens(note);
            if (cost <= reserve) {
                // A remainder smaller than the clip marker still gets the whole marker (TokenBudget.clip), so the
                // sum is checked; a larger reserve only shrinks the remainder, so the files alone are sent instead.
                String text = smaller.text() + note;
                if (TokenBudget.estimateTokens(text) <= budget) {
                    return new DiffSelection(text, smaller.omitted());
                }
                break;
            }
            reserve = cost;
        }
        return new DiffSelection(packed.text(), packed.omitted()); // no room even for the note: the files alone
    }

    /** The path the rendered diff shows for a file, as {@link DiffRenderer} names it. */
    static String displayPath(FilePatch patch) {
        return patch.newPath() != null ? patch.newPath() : patch.oldPath();
    }

    /** One file's rendered diff and the path it is named by. */
    private record Rendered(String path, String text) {
    }

    /**
     * The files packed into a budget.
     *
     * @param firstClipped whether no whole file fit and the text is the start of the first omitted file
     */
    private record Packed(String text, List<String> omitted, boolean firstClipped) {
    }

    private static Packed pack(List<Rendered> files, int budget) {
        StringBuilder kept = new StringBuilder();
        List<String> omitted = new ArrayList<>();
        String firstSkipped = null;
        long used = 0;
        for (Rendered file : files) {
            int cost = TokenBudget.estimateTokens(file.text());
            if (used + cost <= budget) {
                kept.append(file.text());
                used += cost;
                continue;
            }
            omitted.add(file.path());
            if (firstSkipped == null) {
                firstSkipped = file.text();
            }
        }
        if (kept.isEmpty() && firstSkipped != null) {
            return new Packed(TokenBudget.clip(firstSkipped, budget), omitted, true);
        }
        return new Packed(kept.toString(), omitted, false);
    }

    /** The note after the files: the paths left out, the first marked when the model saw its start. */
    private static String omittedNote(Packed packed) {
        List<String> omitted = packed.omitted();
        StringBuilder note = new StringBuilder("\n\n").append(OMITTED_HEADING).append("\n\n");
        int listed = Math.min(omitted.size(), LISTED_PATHS);
        for (int i = 0; i < listed; i++) {
            note.append("- ").append(omitted.get(i));
            if (i == 0 && packed.firstClipped()) {
                note.append(" (shown only in part)");
            }
            note.append('\n');
        }
        if (omitted.size() > listed) {
            note.append("- and ").append(omitted.size() - listed).append(" more\n");
        }
        note.append("\nThese files are changed by this pull request, but you have not seen their changes. Do not claim")
                .append(" that a change is missing from them or was not propagated to them, or that a caller,")
                .append(" implementation or any other code you cannot see was not updated.");
        return note.toString();
    }
}
