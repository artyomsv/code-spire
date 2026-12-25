package dev.codespire.orchestrator.work;

import dev.codespire.worksource.TicketTitle;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * What a work item keeps of its ticket: the title and the names of the labels. Each has times of its own, because a read can
 * give the title and no complete list of labels.
 */
record KeptTicket(Value<String> title, Value<Set<String>> labels) {

    /**
     * One encrypted value.
     *
     * @param ciphertext null when there is none, or when another account or token stored it
     * @param plain null as well when the ciphertext cannot be read
     * @param changedAt the tracker's time of the ticket's last change, in the read that gave the value
     * @param readAt when that read began
     */
    record Value<T>(byte[] ciphertext, T plain, Instant changedAt, Instant readAt) {
        /** @param observed what the read says; null when it says nothing about this value */
        boolean takes(T observed, TicketTitle read) {
            return observed != null && TitleReadOrder.mayReplace(read, readAt, changedAt);
        }

        /** Whether more than {@link #readAt} moves. */
        boolean changesWith(T observed, TicketTitle read) {
            return takes(observed, read)
                    && (readAt == null || !observed.equals(plain) || !Objects.equals(read.changedAt(), changedAt));
        }

        /** An unchanged value keeps its bytes, so a ticket that changed elsewhere sends no change notice (V172). */
        Value<T> after(T observed, TicketTitle read, Supplier<byte[]> encrypted) {
            if (!takes(observed, read)) return this;
            return new Value<>(observed.equals(plain) ? ciphertext : encrypted.get(), observed, read.changedAt(), read.readStartedAt());
        }
    }

    /** A blank title says nothing. */
    static String titleIn(TicketTitle read) {
        return read.text().isBlank() ? null : read.text();
    }

    /** Labels are kept only beside a title. */
    static Set<String> labelsIn(TicketTitle read) {
        return read.text().isBlank() ? null : read.labels();
    }

    boolean changesWith(TicketTitle read) {
        return title.changesWith(titleIn(read), read) || labels.changesWith(labelsIn(read), read);
    }
}
