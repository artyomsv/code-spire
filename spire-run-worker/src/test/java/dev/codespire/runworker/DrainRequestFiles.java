package dev.codespire.runworker;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** What the script does with the files of one call, played by a test. */
record DrainRequestFiles(Path directory) {

    static DrainRequestFiles ask(Path parent) throws IOException {
        DrainRequestFiles files = new DrainRequestFiles(Files.createTempDirectory(parent, DrainRequests.PREFIX));
        Files.createFile(files.directory.resolve(DrainRequests.ASK));
        return files;
    }

    boolean isTaken() {
        return Files.exists(directory.resolve(DrainRequests.TAKEN));
    }

    boolean isAnswered() {
        return Files.exists(directory.resolve(DrainRequests.ANSWER));
    }

    String answer() throws IOException {
        return Files.readString(directory.resolve(DrainRequests.ANSWER)).strip();
    }

    /** As the script does at its end, whatever the end is. */
    void end() throws IOException {
        Path over = Files.move(directory, directory.resolveSibling(DrainRequests.WITHDRAWN + directory.getFileName()));
        for (String file : List.of(DrainRequests.TAKEN, DrainRequests.ANSWER)) {
            Files.deleteIfExists(over.resolve(file));
        }
        Files.delete(over);
    }

    /** As the script does when nobody answered. @return whether the worker had not taken it */
    boolean withdraw() {
        return directory.resolve(DrainRequests.ASK).toFile().renameTo(directory.resolve("withdrawn").toFile());
    }
}
