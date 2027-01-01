package dev.codespire.orchestrator.work;

import static dev.codespire.orchestrator.work.SlotCountStatesTest.SIDES;
import static dev.codespire.orchestrator.work.SlotCountStatesTest.choices;
import static dev.codespire.orchestrator.work.SlotCountStatesTest.require;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.store.HostPlace;
import dev.codespire.orchestrator.factory.RunTarget;
import dev.codespire.orchestrator.work.SlotCountStatesTest.Command;
import dev.codespire.orchestrator.work.SlotCountStatesTest.Kind;
import dev.codespire.orchestrator.work.SlotCountStatesTest.Listed;
import dev.codespire.orchestrator.work.SlotCountStatesTest.Row;
import dev.codespire.orchestrator.work.SlotCountStatesTest.Side;
import dev.codespire.orchestrator.work.SlotCountStatesTest.State;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** The states of {@link SlotCountStatesTest} with hosts, for the commands where it counts on which host a finished build is. */
class SlotCountHostStatesTest {

    private static final String A = "test:TEST-a";

    private static final String B = "test:TEST-b";

    private static List<Command> commands() {
        List<Command> all = new ArrayList<>();
        for (Listed listed : List.of(Listed.BY_NOBODY, Listed.BY_0, Listed.BY_1)) {
            all.add(new Command(Row.FINISHED, listed, 0));
            all.add(new Command(Row.FINISHED, listed, 0, A));
            all.add(new Command(Row.FINISHED, listed, 0, B));
            all.add(new Command(Row.OPEN, listed, 0));
        }
        all.add(new Command(Row.OPEN, Listed.BY_NOBODY, 1));
        return all;
    }

    private static List<State> statesOn(String first, String second) {
        List<List<Command>> choices = choices(commands());
        List<Side> sides = Stream.concat(SIDES.stream(), Stream.of(new Side(Kind.STOPPED, 0))).toList();
        return sides.stream().flatMap(one -> sides.stream().flatMap(two -> choices.stream()
                .map(commands -> new State(List.of(one.on(first), two.on(second)), commands)))).filter(State::isPossible).toList();
    }

    /**
     * A slot of the other host is of no use for the check of a build on a disk, and a run that an absent worker left there
     * takes none here: {@code SlotCountStatesTest.check} asks for the exact number of free slots then.
     */
    @Test
    void everySmallStateOfTwoHostsKeepsThePromisesOnEachHost() {
        List<State> states = statesOn(A, B);
        for (State state : states) {
            SlotCountStatesTest.check(state);
            checkTheNextOneOn(A, state);
            checkTheNextOneOn(B, state);
        }
        assertTrue(states.size() > 10_000, "guards the guard: " + states.size());
    }

    private static boolean isReadBy(State state, int side, String place) {
        return HostPlace.admits(place, state.sides().get(side).host());
    }

    /** What the queue does with a row whose build is on the disk of {@code host}. */
    private static void checkTheNextOneOn(String host, State state) {
        FactorySlots.Usage usage = state.usage();
        long there = LongStream.of(0, 1).filter(side -> isReadBy(state, (int) side, host))
                .map(side -> state.roomForNewWork((int) side)).sum();
        require(usage.free(SlotNeeds.of(host)) <= Math.min(there, usage.free()), "it has a slot there only when that host has one", state);
        if (usage.free(SlotNeeds.of(host)) == 0) {
            return;
        }
        RunTarget target = usage.target(SlotNeeds.of(host), "TEST-next");
        if (target.workerId() != null) {
            require(isReadBy(state, Integer.parseInt(target.workerId()), host), "never a worker that cannot read it", state);
            State next = state.with(new Command(Row.OPEN, Listed.BY_NOBODY, target.partition()));
            require(next.usage().free(SlotNeeds.of(host)) == usage.free(SlotNeeds.of(host)) - 1, "it takes a slot of that host", state);
        }
    }

    private static State withoutHosts(State state) {
        return new State(state.sides().stream().map(side -> side.on(null)).toList(), state.commands().stream()
                .map(command -> new Command(command.row(), command.listed(), command.partition())).toList());
    }

    /** One host with two workers, or a worker of an older version beside a new one: the place changes no count and no target. */
    @Test
    void whereEachWorkerReadsEveryBuildAllIsCountedAsBefore() {
        for (String second : new String[] {A, null}) {
            for (State state : statesOn(A, second)) {
                if (state.commands().stream().noneMatch(command -> command.isFinishedOn(B))) {
                    FactorySlots.Usage before = withoutHosts(state).usage();
                    FactorySlots.Usage now = state.usage();
                    require(now.free() == before.free() && now.free(SlotNeeds.of(A)) == before.free() && now.inUse() == before.inUse()
                            && now.unplaced() == before.unplaced() && now.byRepository().equals(before.byRepository()), "the counts", state);
                    require(now.target(SlotNeeds.of(A), "TEST-next").equals(before.target("TEST-next")), "the target", state);
                }
            }
        }
    }
}
