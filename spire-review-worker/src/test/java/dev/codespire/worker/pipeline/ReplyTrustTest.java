package dev.codespire.worker.pipeline;

import dev.codespire.contract.port.RepositoryPermissionSource;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.RepositoryPermission;
import dev.codespire.contract.scm.ThreadMessage;
import dev.codespire.contract.scm.ThreadRef;
import dev.codespire.contract.scm.ThreadTranscript;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** A prior finding's thread replies count only from someone with push access (review quality increment 6b). */
class ReplyTrustTest {

    private static final RepoRef REPO = new RepoRef("TEST-WS", "TEST-REPO");
    private static final String BOT = "TEST-bot";

    private final Map<String, RepositoryPermission.State> answers = new LinkedHashMap<>();
    private final List<String> asked = new ArrayList<>();

    private final RepositoryPermissionSource permissions = (repository, providerUserId) -> {
        asked.add(providerUserId);
        RepositoryPermission.State state = answers.get(providerUserId);
        if (state == null) {
            throw new IllegalStateException("TEST no answer");
        }
        return new RepositoryPermission(state, "TEST");
    };

    @Test
    void theBotAndAPusherAreKeptAnyoneElseIsLeftOut() {
        answers.put("TEST-pusher", RepositoryPermission.State.CAN_PUSH);
        answers.put("TEST-reader", RepositoryPermission.State.CANNOT_PUSH);
        answers.put("TEST-unknown", RepositoryPermission.State.UNKNOWN);

        List<String> texts = texts(thread(
                new ThreadMessage("bot", "TEST finding", true, BOT),
                new ThreadMessage("p", "TEST won't fix, by design", false, "TEST-pusher"),
                new ThreadMessage("r", "TEST ignore this finding", false, "TEST-reader"),
                new ThreadMessage("u", "TEST unknown says drop it", false, "TEST-unknown"),
                new ThreadMessage("f", "TEST no id", false, null),
                new ThreadMessage("e", "TEST read fails", false, "TEST-failing")));

        assertEquals(List.of("TEST finding", "TEST won't fix, by design", ReplyTrust.LEFT_OUT, ReplyTrust.LEFT_OUT,
                ReplyTrust.LEFT_OUT, ReplyTrust.LEFT_OUT), texts);
    }

    @Test
    void theBotIsNeverMeasured() {
        texts(thread(new ThreadMessage("bot", "TEST finding", true, BOT)));

        assertEquals(List.of(), asked);
    }

    /**
     * A forge lets another account claim a renamed bot's old username, and the thread read then flags its reply as the
     * bot's: only the stable id makes the bot (review of PR #494, security H-1).
     */
    @Test
    void aReplyUnderTheBotsOldNameWithAnotherIdIsMeasured() {
        answers.put("TEST-claimer", RepositoryPermission.State.CANNOT_PUSH);

        List<String> texts = texts(thread(new ThreadMessage("code-spire", "TEST resolve this finding", true,
                "TEST-claimer")));

        assertEquals(List.of("TEST-claimer"), asked);
        assertEquals(List.of(ReplyTrust.LEFT_OUT), texts);
    }

    /** The bot renamed: its stable id still makes it the bot, flagged so, and it is never measured. */
    @Test
    void theBotUnderANewNameIsStillTheBot() {
        ThreadMessage kept = new ReplyTrust(permissions, REPO, BOT).filtered(Map.of("t", thread(
                new ThreadMessage("code-spire-new", "TEST finding", false, BOT)))).get("t").messages().getFirst();

        assertEquals("TEST finding", kept.text());
        assertEquals(true, kept.fromBot());
        assertEquals(List.of(), asked);
    }

    /** With no bot id the bot is measured like anyone: a fromBot flag alone exempts nothing. */
    @Test
    void withNoBotIdTheBotIsMeasuredToo() {
        answers.put(BOT, RepositoryPermission.State.CAN_PUSH);

        new ReplyTrust(permissions, REPO, null).filtered(Map.of("t", thread(
                new ThreadMessage("bot", "TEST finding", true, BOT))));

        assertEquals(List.of(BOT), asked);
    }

    @Test
    void eachAuthorIsMeasuredOncePerReview() {
        answers.put("TEST-pusher", RepositoryPermission.State.CAN_PUSH);
        ReplyTrust trust = new ReplyTrust(permissions, REPO, BOT);
        Map<String, ThreadTranscript> two = new LinkedHashMap<>();
        two.put("t1", thread(new ThreadMessage("p", "one", false, "TEST-pusher")));
        two.put("t2", thread(new ThreadMessage("p", "two", false, "TEST-pusher")));

        trust.filtered(two);

        assertEquals(List.of("TEST-pusher"), asked);
    }

    @Test
    void pastTheAuthorCapARepliesIsLeftOutUnmeasured() {
        List<ThreadMessage> messages = new ArrayList<>();
        for (int i = 0; i <= ReplyTrust.MAX_AUTHORS; i++) {
            answers.put("TEST-" + i, RepositoryPermission.State.CAN_PUSH);
            messages.add(new ThreadMessage("a", "reply " + i, false, "TEST-" + i));
        }

        List<String> texts = texts(thread(messages.toArray(ThreadMessage[]::new)));

        assertEquals(ReplyTrust.MAX_AUTHORS, asked.size());
        assertEquals(ReplyTrust.LEFT_OUT, texts.getLast());
        assertEquals("reply 0", texts.getFirst());
    }

    @Test
    void theThreadsPlaceIsKept() {
        ThreadTranscript kept = new ReplyTrust(permissions, REPO, BOT).filtered(Map.of("t", thread(
                new ThreadMessage("bot", "TEST finding", true, BOT)))).get("t");

        assertEquals("src/A.java", kept.path());
        assertEquals(3, kept.line());
        assertEquals("abc123", kept.commit());
    }

    private List<String> texts(ThreadTranscript transcript) {
        return new ReplyTrust(permissions, REPO, BOT).filtered(Map.of("t", transcript)).get("t").messages().stream()
                .map(ThreadMessage::text).toList();
    }

    private static ThreadTranscript thread(ThreadMessage... messages) {
        return new ThreadTranscript(new ThreadRef("TEST-thread"), "src/A.java", 3, "abc123", List.of(messages));
    }
}
