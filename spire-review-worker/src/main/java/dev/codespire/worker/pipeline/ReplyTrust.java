package dev.codespire.worker.pipeline;

import dev.codespire.contract.port.RepositoryPermissionSource;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.RepositoryPermission;
import dev.codespire.contract.scm.ThreadMessage;
import dev.codespire.contract.scm.ThreadTranscript;
import org.jboss.logging.Logger;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The replies a re-review may weigh in a prior finding's thread (review quality increment 6b). A reply such as "won't
 * fix, because…" settles a finding, so it counts only from someone with push access to the repository, measured with
 * the review's own SCM credential, as /fix and the fork links (step 8b) measure it. Anyone else's reply is a lever to
 * silence a finding, so it is replaced by one fixed line saying a reply was left out; the bot's own messages stay.
 *
 * <p>The bot is known by its stable forge id only ({@code botAccountId}), never by the {@code fromBot} flag a thread
 * read sets from the bot's username: a forge lets another account claim a renamed user's old name, and that account's
 * reply would otherwise skip the measurement (review of PR #494, security H-1). With no bot id, the bot's own messages
 * are measured like anyone's.
 *
 * <p>Unknown is not trusted: a reply with no stable author id, a permission the forge will not tell, a failed read,
 * and every author past {@link #MAX_AUTHORS} are left out. Each author is measured once per review.
 */
final class ReplyTrust {

    private static final Logger LOG = Logger.getLogger(ReplyTrust.class);

    /** Distinct reply authors measured per review; past it, a reply is left out unmeasured. */
    static final int MAX_AUTHORS = 10;

    /** What the model reads in place of a reply it may not weigh. Fixed text: nothing of the reply is kept. */
    static final String LEFT_OUT = "[A reply from someone without push access to this repository was left out.]";

    private final RepositoryPermissionSource permissions;
    private final RepoRef repo;
    private final String botId;
    private final Map<String, Boolean> measured = new HashMap<>();

    /** @param botId the reviewer bot's stable forge id, or null when the registration has none */
    ReplyTrust(RepositoryPermissionSource permissions, RepoRef repo, String botId) {
        this.permissions = permissions;
        this.repo = repo;
        this.botId = botId == null || botId.isBlank() ? null : botId;
    }

    /** Every transcript with each untrusted reply replaced by {@link #LEFT_OUT}; the map's order is kept. */
    Map<String, ThreadTranscript> filtered(Map<String, ThreadTranscript> transcripts) {
        Map<String, ThreadTranscript> out = new LinkedHashMap<>();
        transcripts.forEach((ref, transcript) -> out.put(ref, filtered(transcript)));
        return out;
    }

    private ThreadTranscript filtered(ThreadTranscript transcript) {
        List<ThreadMessage> kept = new ArrayList<>();
        for (ThreadMessage message : transcript.messages()) {
            if (botId != null && botId.equals(message.authorId())) {
                // The bot by its stable id, whatever its name is now: kept, never measured.
                kept.add(new ThreadMessage(message.author(), message.text(), true, message.authorId()));
            } else if (canPush(message.authorId())) {
                // Shown as the forge named it: a name that matches the bot's old username is not the bot.
                kept.add(new ThreadMessage(message.author(), message.text(), false, message.authorId()));
            } else {
                kept.add(new ThreadMessage("", LEFT_OUT, false));
            }
        }
        return new ThreadTranscript(transcript.threadRef(), transcript.path(), transcript.line(), transcript.commit(),
                kept);
    }

    /**
     * Whether {@code actorId} may decline a finding (round-aware re-review, slice 3): a person with push access who is
     * not the bot. With no known bot id nobody may, since the bot could not be told apart from a person.
     */
    boolean mayDecide(String actorId) {
        return botId != null && actorId != null && !botId.equals(actorId) && canPush(actorId);
    }

    private boolean canPush(String authorId) {
        if (authorId == null || authorId.isBlank()) {
            return false;
        }
        Boolean known = measured.get(authorId);
        if (known != null) {
            return known;
        }
        if (measured.size() >= MAX_AUTHORS) {
            return false;
        }
        boolean push = measure(authorId);
        measured.put(authorId, push);
        return push;
    }

    private boolean measure(String authorId) {
        try {
            RepositoryPermission permission = permissions.permission(repo, authorId);
            return permission != null && permission.state() == RepositoryPermission.State.CAN_PUSH;
        } catch (RuntimeException e) {
            LOG.debugf("permission of a thread reply's author on %s not read: %s", repo.full(),
                    e.getClass().getSimpleName());
            return false;
        }
    }
}
