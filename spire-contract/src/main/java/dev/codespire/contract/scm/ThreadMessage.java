package dev.codespire.contract.scm;

/** One message in a review-thread transcript. {@code fromBot} lets the prompt label the bot's own turns. */
public record ThreadMessage(String author, String text, boolean fromBot, String authorId) {

    /** Without the author's stable id: a forge or a test that does not read it. Such a reply is never trusted. */
    public ThreadMessage(String author, String text, boolean fromBot) {
        this(author, text, fromBot, null);
    }
}
