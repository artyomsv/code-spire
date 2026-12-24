package dev.codespire.contract.scm;

import java.util.List;

/**
 * One review thread the forge reports as unresolved. {@code ref} is the {@link ThreadRef} value of its first comment.
 * An author id is the stable provider id, and blank when the forge names none (a deleted account): a blank id is never
 * taken for anyone. {@code recent} is the end of the conversation, oldest first.
 *
 * @param id   the forge's own handle of the thread, which only the adapter reads
 * @param path the file, null when the forge names none
 * @param line the line in the file now, null for a thread on an older version of it or on the whole file
 */
public record OpenReviewThread(String id, String ref, String url, String path, Integer line, String openedBy, List<Comment> recent) {

    public OpenReviewThread {
        recent = List.copyOf(recent);
    }

    /** One comment of the thread: who wrote it and its text, which may quote source. */
    public record Comment(String authorId, String body) {
    }
}
