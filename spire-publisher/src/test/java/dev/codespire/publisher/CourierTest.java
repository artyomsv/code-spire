package dev.codespire.publisher;

import dev.codespire.secrets.SealedEnvelope;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@code spire-courier}: one sealed line of the sign-in result at TERM, or the NONE marker, and nothing else. */
class CourierTest {

    private static final KeyPair KEYS = SealedEnvelope.newKeyPair();

    private static final String PUBLIC_KEY = SealedEnvelope.encodePublicKey(KEYS.getPublic());

    private static final String MARKER = "TEST-credential-marker";

    @TempDir
    Path root;

    private final ByteArrayOutputStream output = new ByteArrayOutputStream();

    private final ByteArrayOutputStream errors = new ByteArrayOutputStream();

    private final Streams streams = new Streams(new PrintStream(output, true, StandardCharsets.UTF_8),
            new PrintStream(errors, true, StandardCharsets.UTF_8));

    private String printed() {
        return output.toString(StandardCharsets.UTF_8);
    }

    /** Runs the courier with TERM already given, as the pod does when the sign-in container exits. */
    private String lineAtTerm(Path file) {
        CountDownLatch term = new CountDownLatch(1);
        term.countDown();
        int exit = CourierMain.run(new String[] {"--file", file.toString(), "--public-key", PUBLIC_KEY}, streams, term);
        assertEquals(0, exit);
        String printed = printed();
        assertTrue(printed.endsWith(System.lineSeparator()), printed);
        String line = printed.substring(0, printed.length() - System.lineSeparator().length());
        assertFalse(line.contains("\n"), "one line only");
        return line;
    }

    private Path credentialFile() throws IOException {
        return Files.writeString(root.resolve("auth.json"), "{\"token\":\"" + MARKER + "\"}");
    }

    @Test
    void onTermItPrintsOneSealedLineOfTheFile() throws Exception {
        Path file = credentialFile();

        String line = lineAtTerm(file);

        assertTrue(line.startsWith(SealedEnvelope.PREFIX), line);
        assertFalse(line.contains(MARKER), line);
        assertArrayEquals(Files.readAllBytes(file), SealedEnvelope.open(line, KEYS.getPrivate()).orElseThrow());
    }

    @Test
    void aMissingFilePrintsNone() {
        assertEquals(SealedEnvelope.NONE, lineAtTerm(root.resolve("absent.json")));
    }

    @Test
    void anEmptyFilePrintsNone() throws Exception {
        assertEquals(SealedEnvelope.NONE, lineAtTerm(Files.createFile(root.resolve("empty.json"))));
    }

    @Test
    void aFileOverTheBoundPrintsNone() throws Exception {
        Path file = Files.write(root.resolve("large.json"), new byte[SealedEnvelope.MAX_PLAIN_BYTES + 1]);

        assertEquals(SealedEnvelope.NONE, lineAtTerm(file));
    }

    @Test
    void aFileAtTheBoundIsSealed() throws Exception {
        Path file = Files.write(root.resolve("full.json"), new byte[SealedEnvelope.MAX_PLAIN_BYTES]);

        assertTrue(lineAtTerm(file).startsWith(SealedEnvelope.PREFIX));
    }

    @Test
    void aSymbolicLinkIsNotFollowed() throws Exception {
        Path target = credentialFile();
        Path link = Files.createSymbolicLink(root.resolve("link.json"), target);

        assertEquals(SealedEnvelope.NONE, lineAtTerm(link));
    }

    @Test
    void aDirectoryPrintsNone() throws Exception {
        assertEquals(SealedEnvelope.NONE, lineAtTerm(Files.createDirectory(root.resolve("dir"))));
    }

    @Test
    void itPrintsNothingBeforeTerm() throws Exception {
        Path file = credentialFile();
        CountDownLatch term = new CountDownLatch(1);
        AtomicInteger exit = new AtomicInteger(-1);
        String[] args = {"--file", file.toString(), "--public-key", PUBLIC_KEY};
        Thread thread = new Thread(() -> exit.set(CourierMain.run(args, streams, term)));

        thread.start();
        thread.join(1_000);

        assertTrue(thread.isAlive(), "the courier waits for TERM");
        assertEquals("", printed());
        term.countDown();
        thread.join(10_000);
        assertFalse(thread.isAlive());
        assertEquals(0, exit.get());
        assertTrue(printed().startsWith(SealedEnvelope.PREFIX), printed());
    }

    @Test
    void aRelativePathOrAnUnknownArgumentIsBadArguments() {
        CountDownLatch never = new CountDownLatch(1);
        String[][] bad = {
            {"--file", "relative/auth.json", "--public-key", PUBLIC_KEY},
            {"--file", "/TEST/auth.json", "--public-key", PUBLIC_KEY, "--TEST-unknown", "x"},
            {"--file", "/TEST/auth.json", "--public-key", "TEST-not-a-key"},
            {"--file", "/TEST/auth.json"},
            {"--file"},
            {},
        };

        for (String[] args : bad) {
            assertEquals(CourierMain.BAD_ARGUMENTS, CourierMain.run(args, streams, never), String.join(" ", args));
        }
        assertEquals("", printed(), "nothing on stdout for bad arguments");
        assertFalse(errors.toString(StandardCharsets.UTF_8).contains("TEST-"), "no argument value is echoed");
    }

    @Test
    void aReadFailurePrintsNoneAndNeverTheExceptionText() {
        Courier courier = new Courier(root.resolve("auth.json"), KEYS.getPublic(), file -> {
            throw new IOException(MARKER);
        });
        Courier failing = new Courier(root.resolve("auth.json"), KEYS.getPublic(), file -> {
            throw new IllegalStateException(MARKER);
        });

        assertEquals(SealedEnvelope.NONE, courier.line());
        assertEquals(SealedEnvelope.NONE, failing.line());
        assertFalse(printed().contains(MARKER));
        assertFalse(errors.toString(StandardCharsets.UTF_8).contains(MARKER));
    }
}
