package dev.codespire.scm.gitlab;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.contract.port.CommentSink;
import dev.codespire.contract.port.ForgeBodyLimit;
import dev.codespire.contract.port.ScmType;
import dev.codespire.contract.port.ThreadSource;
import dev.codespire.contract.scm.Author;
import dev.codespire.contract.scm.CommentKind;
import dev.codespire.contract.scm.CommentRef;
import dev.codespire.contract.scm.InlineAnchor;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.Side;
import dev.codespire.contract.scm.ThreadMessage;
import dev.codespire.contract.scm.ThreadRef;
import dev.codespire.contract.scm.ThreadTranscript;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * GitLab write adapter (SCM-MAPPING §4-§6). The PR summary is a merge-request
 * NOTE; an inline comment opens a DISCUSSION anchored by a {@code position}
 * carrying a base/start/head SHA triple plus the old/new path and line (a wrong
 * line/side combination is rejected with HTTP 400). {@link ThreadRef} carries the
 * {@code discussion_id} — replies POST to
 * {@code .../discussions/{discussion_id}/notes}.
 *
 * <p>The base and start SHAs are read from the merge request here rather than carried in through the
 * SPI. Only this API needs them, so having the shared contract transport a SHA triple made every
 * other provider's events carry two permanently-null fields and put a GitLab-shaped type in the core.
 */
public class GitLabCommentSink implements CommentSink, ThreadSource {

    /** A GitLab username: letters, digits, dots, underscores and hyphens. */
    private static final java.util.regex.Pattern LOGIN = java.util.regex.Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");

    // Bounds thread re-fetch on a pathological MR (100 notes/page × pages).
    private static final int MAX_THREAD_PAGES = 20;
    private static final System.Logger LOG = System.getLogger(GitLabCommentSink.class.getName());

    private final GitLabClient client;
    private final String brokeredBotUsername;

    /**
     * The MR's {@code diff_refs}, cached per merge request. A review posts many findings in one batch
     * and the refs do not move between them, so this is one extra GET per review, not per finding.
     */
    private final Map<String, Map<String, Object>> anchorShas = new HashMap<>();

    public GitLabCommentSink(GitLabClient client) {
        this(client, null);
    }

    /**
     * @param botUsername the registry's bot username — GitLab exposes a note's author as a username, so
     *                    this is what attributes the bot's own turns without a live {@code GET /user}
     *                    per fetch. Null falls back to that lookup.
     */
    public GitLabCommentSink(GitLabClient client, String botUsername) {
        this.client = client;
        this.brokeredBotUsername = botUsername;
    }

    /** A login mention: GitHub and GitLab link {@code @login} and notify that account. */
    @Override
    public Optional<String> mention(Author author) {
        if (author == null || author.username() == null || !LOGIN.matcher(author.username()).matches()) {
            return Optional.empty();
        }
        return Optional.of("@" + author.username());
    }

    @Override
    public ScmType type() {
        return ScmType.GITLAB;
    }

    @Override
    public CommentRef postSummary(RepoRef repo, long prId, String bodyMd) {
        String path = GitLabDiffSource.mrPath(repo, prId) + "/notes";
        JsonNode created = client.postJson(path, Map.of("body", fit(repo, prId, bodyMd)));
        String id = requireId(created.path("id"), path);
        return new CommentRef(id, new ThreadRef(id), CommentKind.SUMMARY);
    }

    @Override
    public CommentRef postInline(RepoRef repo, long prId, String headCommit, InlineAnchor anchor, String bodyMd) {
        Map<String, Object> position = new HashMap<>(anchorShas(repo, prId, headCommit));
        position.put("position_type", "text");
        position.put("old_path", anchor.srcPath());
        position.put("new_path", anchor.path());
        // Only the side(s) the line exists on are sent — GitLab 400s on a bad combo.
        if (anchor.oldLine() != null) {
            position.put("old_line", anchor.oldLine());
        }
        if (anchor.newLine() != null) {
            position.put("new_line", anchor.newLine());
        }
        // A NEW-side finding spanning multiple lines within one hunk posts a GitLab line_range.
        if (anchor.side() == Side.NEW && anchor.endNewLine() != null && anchor.endNewLine() > anchor.newLine()) {
            position.put("line_range", Map.of(
                    "start", Map.of("type", "new", "new_line", anchor.newLine()),
                    "end", Map.of("type", "new", "new_line", anchor.endNewLine())));
        }

        String path = GitLabDiffSource.mrPath(repo, prId) + "/discussions";
        JsonNode created = client.postJson(path, Map.of("body", fit(repo, prId, bodyMd), "position", position));
        String discussionId = requireId(created.path("id"), path);
        String noteId = firstNoteId(created, discussionId);
        return new CommentRef(noteId, new ThreadRef(discussionId), CommentKind.INLINE);
    }

    /**
     * The base/start/head triple GitLab's {@code position} requires, read from the merge request.
     *
     * <p>The triple must be internally consistent or the API rejects the position, so all three come
     * from the same {@code diff_refs} read. When GitLab's head no longer matches the commit we were
     * asked to post against, the MR moved after the caller's head check — logged, because the anchor
     * then belongs to a newer revision than the one reviewed.
     */
    private Map<String, Object> anchorShas(RepoRef repo, long prId, String headCommit) {
        return anchorShas.computeIfAbsent(repo.full() + "!" + prId, key -> {
            JsonNode refs = client.getJson(GitLabDiffSource.mrPath(repo, prId)).path("diff_refs");
            String head = blankToNull(refs.path("head_sha").asText(""));
            if (headCommit != null && head != null && !head.equals(headCommit)) {
                LOG.log(System.Logger.Level.WARNING,
                        "MR " + repo.full() + "!" + prId + " reports head " + head
                                + " but the run posts against " + headCommit
                                + " — anchoring to the MR's current revision");
            }
            Map<String, Object> shas = new HashMap<>();
            shas.put("base_sha", blankToNull(refs.path("base_sha").asText("")));
            shas.put("start_sha", blankToNull(refs.path("start_sha").asText("")));
            shas.put("head_sha", head);
            return shas;
        });
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    @Override
    public CommentRef replyInThread(RepoRef repo, long prId, ThreadRef thread, String bodyMd) {
        String discussionPath = GitLabDiffSource.mrPath(repo, prId) + "/discussions/" + thread.value() + "/notes";
        try {
            JsonNode created = client.postJson(discussionPath, Map.of("body", fit(repo, prId, bodyMd)));
            return new CommentRef(requireId(created.path("id"), discussionPath), thread, CommentKind.REPLY);
        } catch (GitLabApiException notADiscussion) {
            if (!notADiscussion.isNotFound()) {
                throw notADiscussion;
            }
            // The ref is a plain note id (a summary conversation), not a discussion_id — reply is a new MR note.
            String notesPath = GitLabDiffSource.mrPath(repo, prId) + "/notes";
            JsonNode created = client.postJson(notesPath, Map.of("body", fit(repo, prId, bodyMd)));
            return new CommentRef(requireId(created.path("id"), notesPath), thread, CommentKind.REPLY);
        }
    }

    /**
     * A discussion's notes each carry {@code resolvable}/{@code resolved} flags. If every
     * resolvable note is already resolved, a human beat us to it (ALREADY_RESOLVED, no PUT);
     * otherwise resolve the whole discussion in one call.
     */
    @Override
    public ThreadResolution resolveThread(RepoRef repo, long prId, ThreadRef thread) {
        String path = GitLabDiffSource.mrPath(repo, prId) + "/discussions/" + thread.value();
        JsonNode discussion = client.getJson(path);
        boolean anyResolvable = false;
        boolean anyUnresolved = false;
        for (JsonNode note : discussion.path("notes")) {
            if (!note.path("resolvable").asBoolean(false)) {
                continue;
            }
            anyResolvable = true;
            if (!note.path("resolved").asBoolean(false)) {
                anyUnresolved = true;
            }
        }
        if (!anyResolvable) {
            // Only diff discussions are resolvable in GitLab; a plain MR-note thread (the summary
            // thread, or a reply chain on an individual note) cannot be resolved at all. Reporting
            // ALREADY_RESOLVED here would claim a resolve we never performed AND suppress the reply,
            // since the caller reads that status as "a human closed it, stay quiet".
            return ThreadResolution.UNSUPPORTED;
        }
        if (!anyUnresolved) {
            return ThreadResolution.ALREADY_RESOLVED;
        }
        client.putJson(path, Map.of("resolved", true));
        return ThreadResolution.RESOLVED_NOW;
    }

    /** In-place summary rewrite on a re-review — the summary is a merge-request note. */
    @Override
    public CommentRef updateComment(RepoRef repo, long prId, ThreadRef thread, String bodyMd) {
        // A summary is posted as a plain MR note, whose id is also its thread ref (postSummary),
        // so the note to rewrite is the ref itself — no discussion lookup needed.
        String commentId = thread.value();
        String path = GitLabDiffSource.mrPath(repo, prId) + "/notes/" + commentId;
        client.putJson(path, Map.of("body", fit(repo, prId, bodyMd)));
        return new CommentRef(commentId, new ThreadRef(commentId), CommentKind.SUMMARY);
    }

    @Override
    public Author getPullRequestAuthor(RepoRef repo, long prId) {
        JsonNode user = client.getJson(GitLabDiffSource.mrPath(repo, prId)).path("author");
        String username = user.path("username").asText("");
        return Author.of(user.path("id").asText(""), username, user.path("name").asText(username));
    }

    /** A discussion carries its notes; the first note's id is the reply/idempotency handle. */
    private static String firstNoteId(JsonNode discussion, String fallback) {
        JsonNode note = discussion.path("notes").path(0).path("id");
        return note.isMissingNode() || note.asText("").isBlank() ? fallback : note.asText();
    }

    /** A 2xx without an id must not flow an empty key into the idempotency store. */
    private static String requireId(JsonNode idNode, String path) {
        String id = idNode.isMissingNode() ? "" : idNode.asText("");
        if (id.isBlank()) {
            throw new GitLabApiException(200, "POST", path, "2xx response carried no id");
        }
        return id;
    }

    @Override
    public ThreadTranscript fetchThread(RepoRef repo, long prId, ThreadRef thread) {
        String botUsername = botUsername();
        String discussionPath = GitLabDiffSource.mrPath(repo, prId) + "/discussions/" + thread.value();
        try {
            return discussionTranscript(client.getJson(discussionPath), thread, botUsername);
        } catch (GitLabApiException notADiscussion) {
            if (!notADiscussion.isNotFound()) {
                throw notADiscussion;
            }
            return noteTailTranscript(repo, prId, thread, botUsername);
        }
    }

    /** A discussion carries its notes and (for a diff discussion) the code anchor on the first note's position. */
    private static ThreadTranscript discussionTranscript(JsonNode discussion, ThreadRef thread, String botUsername) {
        String path = null;
        int line = 0;
        String commit = null;
        List<ThreadMessage> messages = new ArrayList<>();
        for (JsonNode note : discussion.path("notes")) {
            if (note.path("system").asBoolean(false)) {
                continue; // state-change notes are not conversation turns
            }
            JsonNode position = note.path("position");
            if (path == null && position.isObject()) {
                path = position.path("new_path").asText(null);
                line = position.path("new_line").asInt(0);
                commit = nullIfBlank(position.path("head_sha").asText(""));
            }
            messages.add(toMessage(note, botUsername));
        }
        return new ThreadTranscript(thread, path, line, commit, messages);
    }

    /** Fallback for a plain-note ref (a summary conversation): the MR notes tail from the ref onward, no anchor. */
    private ThreadTranscript noteTailTranscript(RepoRef repo, long prId, ThreadRef thread, String botUsername) {
        String root = thread.value();
        List<ThreadMessage> messages = new ArrayList<>();
        boolean pastRoot = false;
        for (int page = 1; page <= MAX_THREAD_PAGES; page++) {
            JsonNode notes = client.getJson(GitLabDiffSource.mrPath(repo, prId) + "/notes?per_page=100&page=" + page);
            int count = 0;
            for (JsonNode note : notes) {
                count++;
                if (!pastRoot) {
                    if (!root.equals(note.path("id").asText())) {
                        continue;
                    }
                    pastRoot = true;
                }
                if (note.path("system").asBoolean(false)) {
                    continue;
                }
                messages.add(toMessage(note, botUsername));
            }
            if (count < 100) {
                break;
            }
            if (page == MAX_THREAD_PAGES) {
                LOG.log(System.Logger.Level.WARNING,
                        "thread " + root + " transcript may be truncated after " + MAX_THREAD_PAGES + " pages");
            }
        }
        return new ThreadTranscript(thread, null, 0, null, messages);
    }

    private static ThreadMessage toMessage(JsonNode note, String botUsername) {
        String username = note.path("author").path("username").asText("");
        String id = note.path("author").path("id").asText("");
        return new ThreadMessage(username, note.path("body").asText("").trim(),
                !username.isEmpty() && username.equals(botUsername), id.isEmpty() ? null : id);
    }

    /** The username used to label the bot's own turns: the brokered one when the orchestrator supplied
     *  it, else a best-effort token-owner lookup whose failure degrades to "" (nothing attributed). */
    private String botUsername() {
        if (brokeredBotUsername != null && !brokeredBotUsername.isBlank()) {
            return brokeredBotUsername;
        }
        try {
            return client.getJson("/user").path("username").asText("");
        } catch (RuntimeException transientFailure) {
            LOG.log(System.Logger.Level.WARNING,
                    "botUsername lookup failed — messages will not be attributed to the bot", transientFailure);
            return "";
        }
    }

    private static String nullIfBlank(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    /** The most GitLab takes in one note, in UTF-8 bytes: its API documents 1,000,000 characters. */
    static final int BODY_LIMIT = 999_000;

    /** A body as GitLab accepts it: clipped to its limit, logged when cut (artyomsv/code-spire#529). */
    private static String fit(RepoRef repo, long prId, String bodyMd) {
        return ForgeBodyLimit.fit(bodyMd, BODY_LIMIT, repo.full() + "#" + prId);
    }
}
