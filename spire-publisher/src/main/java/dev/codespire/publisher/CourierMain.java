package dev.codespire.publisher;

import dev.codespire.secrets.SealedEnvelope;

import java.nio.file.Path;
import java.security.PublicKey;
import java.util.concurrent.CountDownLatch;

/**
 * {@code spire-courier --file <absolute path> --public-key <encoded>}: the sign-in pod's native sidecar (M5 slice 5).
 *
 * <p>It waits for TERM, as {@code spire-publish-none --stay-until-term} does, then reads the file once and prints one
 * line: a sealed envelope, or {@link SealedEnvelope#NONE}. Exit 0 in both cases; exit 2 on bad arguments, before it
 * waits. It prints nothing else, ever: a refusal of its arguments names the usage, never an argument's value.
 */
public final class CourierMain {

    static final int BAD_ARGUMENTS = 2;

    static final String USAGE = "spire-courier: usage: spire-courier --file <absolute path> --public-key <encoded>";

    private CourierMain() {
    }

    /** The parsed arguments. */
    record Settings(Path file, PublicKey to) {
    }

    /**
     * A shutdown hook counts the latch down and waits for the main thread, which prints its line and ends the JVM with
     * {@code halt}: {@code System.exit} would block inside a shutdown already under way.
     */
    public static void main(String[] args) {
        CountDownLatch term = new CountDownLatch(1);
        Thread main = Thread.currentThread();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            term.countDown();
            try {
                main.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }));
        int exitCode = run(args, Streams.system(), term);
        System.out.flush();
        Runtime.getRuntime().halt(exitCode);
    }

    static int run(String[] args, Streams streams, CountDownLatch term) {
        Settings settings;
        try {
            settings = parse(args);
        } catch (IllegalArgumentException e) {
            streams.err().println(USAGE);
            return BAD_ARGUMENTS;
        }
        try {
            term.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            streams.out().println(SealedEnvelope.NONE);
            return 0;
        }
        streams.out().println(new Courier(settings.file(), settings.to()).line());
        streams.out().flush();
        return 0;
    }

    static Settings parse(String[] args) {
        Path file = null;
        PublicKey to = null;
        for (int i = 0; i < args.length; i += 2) {
            if (i + 1 >= args.length) {
                throw new IllegalArgumentException("missing value");
            }
            switch (args[i]) {
                case "--file" -> file = absolute(args[i + 1]);
                case "--public-key" -> to = SealedEnvelope.decodePublicKey(args[i + 1]);
                default -> throw new IllegalArgumentException("unknown argument");
            }
        }
        if (file == null || to == null) {
            throw new IllegalArgumentException("missing argument");
        }
        return new Settings(file, to);
    }

    private static Path absolute(String value) {
        Path path = Path.of(value);
        if (!path.isAbsolute()) {
            throw new IllegalArgumentException("not an absolute path");
        }
        return path;
    }
}
