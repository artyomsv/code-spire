package dev.codespire.orchestrator.work;

import dev.codespire.worksource.TicketTitle;
import java.time.Instant;

/**
 * When a stored title and its labels are shown, and which read of the tracker they come from (artyomsv/code-spire#644).
 *
 * <p>Both go by when a read began and not by when it ended, because a late answer can be an old one. The time is the
 * database's ({@link WorkTitleAccess}), because the reads can run in different orchestrators.
 *
 * <ul>
 * <li><b>Shown</b> only while the newest good read of that ticket began after the newest refusal of it, and after the newest
 * refusal of its whole source. A list that names the ticket is a good read of it; a list that leaves it out says nothing about
 * it. So after a source comes back, each ticket stays hidden until the account has seen it again. Each of the three times only
 * moves forward, so two reads can be noted in any order.
 * <li><b>Replaced</b> only by a read that carries the value and began after the one that gave it. A read that shows the ticket
 * and gives no labels therefore discards none.
 * </ul>
 */
final class TitleReadOrder {
    /** SQL over {@code work_item w} and {@code work_source s}. V180 has the function, because its notices ask the same. */
    static final String SHOWN = "title_shown(w.title_seen_at, w.title_refused_at, s.titles_refused_at)";

    private TitleReadOrder() {
    }

    /** SQL: the later of what {@code column} has and the parameter, which is when a read began. */
    static String forward(String column) {
        return "GREATEST(" + column + ", ?)";
    }

    /**
     * Whether what a read carries may replace a stored value.
     *
     * @param read not when nobody noted its start
     * @param from when the read that gave the stored value began; null when there is none
     * @param changed the tracker's time of the ticket's last change in that read, or null; a tracker can also answer a later
     *                read with an older state
     */
    static boolean mayReplace(TicketTitle read, Instant from, Instant changed) {
        if (read.readStartedAt() == null) return false;
        if (from != null && read.readStartedAt().isBefore(from)) return false;
        return changed == null || read.changedAt() != null && !read.changedAt().isBefore(changed);
    }
}
