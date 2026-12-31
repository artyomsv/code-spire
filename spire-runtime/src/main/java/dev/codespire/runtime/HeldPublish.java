package dev.codespire.runtime;

import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * One publication of a held build ({@link PublicationRuntime#publishHeld(RunHandle, HeldPublish)}).
 *
 * @param binding     what the build is held for
 * @param permitId    names the publisher: a repeated permit observes the same one
 * @param publication the validated description of the publisher
 * @param lines       gets each line of the publisher
 * @param storedImage how to create a publisher without a disk when no container exists
 * @param start       what the arm asks before it makes or starts the publisher
 */
public record HeldPublish(PublicationKey binding, UUID permitId, RunUnitSpec publication, Consumer<String> lines,
                          HeldStart start, StoredImage storedImage) {

    public enum StoredImage { LOCAL_ONLY, ALLOW_PULL }

    public HeldPublish(PublicationKey binding, UUID permitId, RunUnitSpec publication, Consumer<String> lines,
                       HeldStart start) {
        this(binding, permitId, publication, lines, start, StoredImage.LOCAL_ONLY);
    }

    public HeldPublish {
        Objects.requireNonNull(binding, "binding");
        Objects.requireNonNull(permitId, "permitId");
        Objects.requireNonNull(publication, "publication");
        Objects.requireNonNull(lines, "lines");
        Objects.requireNonNull(storedImage, "storedImage");
        Objects.requireNonNull(start, "start");
    }

    /** For a caller that keeps no mark and only says whether the publisher may start. */
    public HeldPublish(PublicationKey binding, UUID permitId, RunUnitSpec publication, Consumer<String> lines,
                       BooleanSupplier allowed) {
        this(binding, permitId, publication, lines, new HeldStart(allowed, () -> true));
    }
}
