package dev.codespire.worksource;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** The order in which an adapter writes a comment: look for an earlier try, ask whether to write, write. */
public final class CommentWrite {
    private CommentWrite() {}

    private record Before(String found, boolean wanted) {}

    /**
     * Nothing is read between the question and the write. A failure of the search or of the question proves that nothing was
     * written ({@link WorkSourceException#beforeWrite}).
     *
     * @param find the id of the same comment from an earlier try, or null
     * @param wanted whether the comment may be written now; not asked when it is there already
     * @return the id of the comment, or null when it was not wanted
     */
    public static String once(Supplier<String> find, BooleanSupplier wanted, Supplier<String> write) {
        Before before = WorkSourceException.beforeWrite(() -> {
            String found = find.get();
            return new Before(found, found != null || wanted.getAsBoolean());
        });
        if (before.found() != null) return before.found();
        return before.wanted() ? write.get() : null;
    }
}
