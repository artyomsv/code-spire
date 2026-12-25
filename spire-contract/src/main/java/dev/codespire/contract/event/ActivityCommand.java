package dev.codespire.contract.event;

/**
 * The command a comment on a pull request starts with.
 *
 * @param word the command in lower case, without its slash
 * @param unrestricted whether everyone who can read the pull request can read the comment; false when its readers are
 *                     limited or not known. Then nothing about the comment may be said where others read it
 */
public record ActivityCommand(String word, boolean unrestricted) {

    /** Null for a comment without a command, as every other comment has none. */
    public static ActivityCommand readByEveryone(String word) {
        return word == null ? null : new ActivityCommand(word, true);
    }

    /** As above, for a comment that only some people can read, or whose readers are not known. */
    public static ActivityCommand readBySome(String word) {
        return word == null ? null : new ActivityCommand(word, false);
    }
}
