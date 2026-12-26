package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import dev.codespire.orchestrator.factory.RunTarget;
import dev.codespire.orchestrator.work.SlotCount.Holder;
import dev.codespire.orchestrator.work.SlotCount.Listing;
import dev.codespire.orchestrator.work.SlotCount.Worker;
import dev.codespire.orchestrator.work.SlotCount.Workers;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Every state of two workers and up to three commands, against what {@link SlotCount} promises. The expected numbers come from
 * a count of its own: the slots of the workers that take work, less the threads that stay busy, less one for each finished build.
 * {@link SlotCountHostStatesTest} has the same with the two workers on two hosts.
 */
class SlotCountStatesTest {

    /** What a worker says. A worker with 0 slots is a draining one. A silent one and a stopped one are away. */
    enum Kind { READS, DRAINS, OLD_VERSION, READS_NOTHING, SILENT, STOPPED }

    record Side(Kind kind, int slots, String host) {

        Side(Kind kind, int slots) {
            this(kind, slots, null);
        }

        /** An older version does not say where it is. */
        Side on(String host) {
            return new Side(kind, slots, kind == Kind.OLD_VERSION ? null : host);
        }

        private boolean isAway() {
            return kind == Kind.SILENT || kind == Kind.STOPPED;
        }

        /** A worker of an older version can be on any host. */
        private boolean isOnAnotherHostThan(Side other) {
            return host != null && other.host() != null && !host.equals(other.host());
        }
    }

    static final List<Side> SIDES = List.of(new Side(Kind.READS, 1), new Side(Kind.READS, 2), new Side(Kind.DRAINS, 0),
            new Side(Kind.OLD_VERSION, 1), new Side(Kind.OLD_VERSION, 2), new Side(Kind.READS_NOTHING, 1), new Side(Kind.SILENT, 1));

    /** CLOSED has no row any more, but a worker may still list it. */
    enum Row { OPEN, PAST_THE_LIMIT, FINISHED, CLOSED }

    /** Which of the two workers list it, and which one did. */
    enum Listed { BY_NOBODY, BY_0, BY_1, BY_BOTH, LEFT_0, LEFT_1 }

    /** The place counts for a finished build only: the host that can read it, or null for any. */
    record Command(Row row, Listed listed, Integer partition, String place) {

        Command(Row row, Listed listed, Integer partition) {
            this(row, listed, partition, null);
        }

        boolean isFinishedOn(String host) {
            return row == Row.FINISHED && host != null && host.equals(place);
        }

        private boolean isListedBy(int side) {
            return listed == Listed.BY_BOTH || listed == (side == 0 ? Listed.BY_0 : Listed.BY_1);
        }

        private boolean everListedBy(int side) {
            return isListedBy(side) || listed == (side == 0 ? Listed.LEFT_0 : Listed.LEFT_1);
        }
    }

    /** Worker 0 reads partition 0, and worker 1 reads partition 1. */
    record State(List<Side> sides, List<Command> commands) {

        boolean isPossible() {
            return Stream.of(0, 1).noneMatch(side -> sides.get(side).kind() == Kind.OLD_VERSION
                    && commands.stream().anyMatch(command -> command.everListedBy(side)));
        }

        private boolean takesWork(int side) {
            Kind other = sides.get(1 - side).kind();
            return switch (sides.get(side).kind()) {
                case READS -> true;
                case OLD_VERSION -> other != Kind.READS;
                case READS_NOTHING -> other != Kind.READS && other != Kind.OLD_VERSION;
                case DRAINS, SILENT, STOPPED -> false;
            };
        }

        private boolean isOnItsWayTo(Command command, int side) {
            return command.row() == Row.OPEN && command.listed() == Listed.BY_NOBODY && command.partition() != null
                    && command.partition() == side && sides.get(side).kind() == Kind.READS;
        }

        /** The slots left on it when its finished builds are gone. */
        private int room(int side) {
            long busy = commands.stream().filter(command -> command.row() != Row.FINISHED && command.isListedBy(side)
                    || isOnItsWayTo(command, side)).count();
            return takesWork(side) ? Math.max(0, sides.get(side).slots() - Math.toIntExact(busy)) : 0;
        }

        /** What a new command may take on this worker when each finished build that only its host can read gets a slot there. */
        long roomForNewWork(int side) {
            return Math.max(0, room(side) - commands.stream().filter(command -> command.isFinishedOn(sides.get(side).host())).count());
        }

        /** What a new command may take when every finished build gets the slot for its check. */
        private long roomForNewWork() {
            long anywhere = commands.stream().filter(command -> command.row() == Row.FINISHED && Stream.of(0, 1)
                    .noneMatch(side -> takesWork(side) && command.isFinishedOn(sides.get(side).host()))).count();
            return Math.max(0, roomForNewWork(0) + roomForNewWork(1) - anywhere);
        }

        private int capacity() {
            return (takesWork(0) ? sides.get(0).slots() : 0) + (takesWork(1) ? sides.get(1).slots() : 0);
        }

        /** Whether a worker at work has it, or will: a command that nobody has counts against the total too, unless it is on another host. */
        private boolean isAccountedFor(Command command) {
            return switch (command.row()) {
                case FINISHED, CLOSED -> true;
                case OPEN, PAST_THE_LIMIT -> Stream.of(0, 1).anyMatch(side ->
                        command.isListedBy(side) && (!sides.get(side).isAway() || sides.get(side).isOnAnotherHostThan(sides.get(1 - side)))
                                || isOnItsWayTo(command, side));
            };
        }

        private boolean worksOnADrainingOneOnly(Command command) {
            return command.row() != Row.FINISHED && Stream.of(0, 1).anyMatch(side -> sides.get(side).kind() == Kind.DRAINS
                    && command.listed() == (side == 0 ? Listed.BY_0 : Listed.BY_1));
        }

        private State without(List<Command> gone) {
            return new State(sides, commands.stream().filter(command -> !gone.contains(command)).toList());
        }

        State with(Command command) {
            return new State(sides, Stream.concat(commands.stream(), Stream.of(command)).toList());
        }

        private Worker worker(int side) {
            Side said = sides.get(side);
            List<Listing> listings = new ArrayList<>();
            for (int index = 0; index < commands.size(); index++) {
                if (commands.get(index).everListedBy(side)) {
                    listings.add(new Listing("TEST-" + index, commands.get(index).isListedBy(side), SlotCountTest.NOW.minusSeconds(1)));
                }
            }
            List<Integer> partitions = switch (said.kind()) {
                case READS, SILENT -> List.of(side);
                case DRAINS, READS_NOTHING, STOPPED -> List.of();
                case OLD_VERSION -> null;
            };
            int silence = said.kind() == Kind.SILENT ? 91 : 1;
            return new Worker("" + side, said.slots(), SlotCountTest.NOW.minusSeconds(silence), said.kind() == Kind.STOPPED,
                    partitions, listings, said.host());
        }

        FactorySlots.Usage usage() {
            List<Holder> open = new ArrayList<>();
            for (int index = 0; index < commands.size(); index++) {
                Command command = commands.get(index);
                if (command.row() != Row.CLOSED) {
                    open.add(new Holder("TEST-" + index, SlotCountTest.REPOSITORY, command.partition(),
                            command.row() == Row.PAST_THE_LIMIT, command.row() == Row.FINISHED, command.place()));
                }
            }
            return SlotCount.of(new Workers(List.of(worker(0), worker(1))), open, SlotCountTest.NOW);
        }
    }

    /** The partition matters only for a command that no worker listed. */
    private static List<Command> commands() {
        List<Command> all = new ArrayList<>();
        for (Row row : Row.values()) {
            for (Listed listed : Listed.values()) {
                all.add(new Command(row, listed, 0));
            }
        }
        all.remove(new Command(Row.CLOSED, Listed.BY_NOBODY, 0));
        for (Row row : List.of(Row.OPEN, Row.PAST_THE_LIMIT)) {
            all.add(new Command(row, Listed.BY_NOBODY, 1));
            all.add(new Command(row, Listed.BY_NOBODY, null));
        }
        return all;
    }

    /** Each choice of up to three, in one order only. */
    static List<List<Command>> choices(List<Command> all) {
        List<List<Command>> choices = new ArrayList<>();
        choices.add(List.of());
        for (int one = 0; one < all.size(); one++) {
            choices.add(List.of(all.get(one)));
            for (int two = one; two < all.size(); two++) {
                choices.add(List.of(all.get(one), all.get(two)));
                for (int three = two; three < all.size(); three++) {
                    choices.add(List.of(all.get(one), all.get(two), all.get(three)));
                }
            }
        }
        return choices;
    }

    static void require(boolean isKept, String promise, State state) {
        if (!isKept) {
            fail(promise + ": " + state + " gives " + state.usage());
        }
    }

    static void check(State state) {
        FactorySlots.Usage usage = state.usage();
        require(usage.capacity() == state.capacity() && usage.free() >= 0 && usage.free() <= usage.capacity(),
                "the free slots are some of those that the workers give", state);
        require(usage.free() <= state.roomForNewWork(), "each finished build has a slot for its check", state);
        if (state.commands().stream().allMatch(state::isAccountedFor)) {
            require(usage.free() == state.roomForNewWork(), "no slot is idle for nothing", state);
        }
        List<Command> elsewhere = state.commands().stream().filter(state::worksOnADrainingOneOnly).toList();
        if (!elsewhere.isEmpty()) {
            require(usage.free() == state.without(elsewhere).usage().free(), "a run on a draining worker takes no slot of another", state);
        }
        if (usage.free() > 0) {
            checkTheNextOne(state, usage);
        }
    }

    /** What the queue does with a free slot: the command goes to a worker with room, and one slot less is free. */
    private static void checkTheNextOne(State state, FactorySlots.Usage usage) {
        RunTarget target = usage.target("TEST-next");
        require(target.workerId() == null || state.room(Integer.parseInt(target.workerId())) > 0, "the chosen worker has room", state);
        State next = state.with(new Command(Row.OPEN, Listed.BY_NOBODY, target.partition()));
        require(next.usage().free() == usage.free() - 1, "a new command takes one slot", state);
    }

    @Test
    void everySmallStateKeepsThePromises() {
        List<List<Command>> choices = choices(commands());
        int seen = 0;
        for (Side first : SIDES) {
            for (Side second : SIDES) {
                for (List<Command> commands : choices) {
                    State state = new State(List.of(first, second), commands);
                    if (state.isPossible()) {
                        check(state);
                        seen++;
                    }
                }
            }
        }
        assertTrue(seen > 100_000, "guards the guard: " + seen);
    }

    @Test
    void withAllWorkClosedEverySlotIsFree() {
        for (Side first : SIDES) {
            for (Side second : SIDES) {
                State state = new State(List.of(first, second), List.of());
                require(state.usage().free() == state.capacity(), "nothing holds a slot", state);
                State left = state.with(new Command(Row.CLOSED, Listed.LEFT_0, 0)).with(new Command(Row.CLOSED, Listed.LEFT_1, 0));
                require(left.usage().free() == state.capacity(), "a run that left and closed holds none", left);
            }
        }
    }
}
