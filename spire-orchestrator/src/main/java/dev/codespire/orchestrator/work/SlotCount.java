package dev.codespire.orchestrator.work;

import dev.codespire.contract.store.HostPlace;
import java.time.Instant;
import java.util.ArrayList;

import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Whose slot a command takes. What a worker says of itself is stronger than the row of the command: a worker lists an id
 * for as long as one of its threads works on it.
 *
 * <ul>
 * <li>Listed by a worker at work: that worker's, with no limit of time.
 * <li>Still in the last list of a worker that stopped or went silent, or whose partitions the broker gave to others: the
 *     total's, until the row closes or the hold limit passes. Its containers may still be there. This is so, too, when another worker listed the id later and it left that
 *     list: a worker lists a command before its claim, so also one that comes twice and is refused. When another host takes builds,
 *     those containers take nothing there: the run is one of a worker that gives slots on their host, else nobody's.
 * <li>On its way: that of the worker that reads its partition now. After a rebalance this is not the one it was sent to.
 * <li>Gone from the list of its worker: the total's for {@link FactorySlots#HANDOVER_LIMIT}, because its result travels on
 *     another topic and its check comes after it. Then nobody's.
 * <li>A finished build whose item did not go on yet: never that of the worker that still lists it, because its thread is about to
 *     end. It keeps a slot for its check. When each worker that takes builds can read it, that is one of the total. On its own
 *     worker it would reserve nothing when other work fills that one or when that one gives no slots, and two slots when two
 *     workers list it. When only some can read it, it is one of those: the worker with the most free slots, or a new build could
 *     take the last slot of that host and the check would wait for hours. With none of them there it is the total's again.
 * <li>Everything else: the total's.
 * </ul>
 *
 * <p>With workers of an older version nothing is ever listed, so each command counts against the total.
 */
final class SlotCount {

    /**
     * One id in the list of one worker.
     *
     * @param isHeld whether its last status still lists the id
     * @param seenAt when the id was listed last, or when it left the list
     */
    record Listing(String holdId, boolean isHeld, Instant seenAt) {
    }

    /**
     * The last status of one worker.
     *
     * @param partitions null when the worker is of a version that does not say
     * @param listings   every id that it listed and that is not forgotten
     * @param host       the host of its run units, or null when the worker is of a version that does not say
     * @param makesImages whether it can make the images of a check with tools; one of an older version cannot
     */
    record Worker(String id, int slots, Instant seenAt, boolean isStopped, List<Integer> partitions, List<Listing> listings,
                  String host, boolean makesImages) {

        /** A worker that makes no images. */
        Worker(String id, int slots, Instant seenAt, boolean isStopped, List<Integer> partitions, List<Listing> listings,
               String host) {
            this(id, slots, seenAt, isStopped, partitions, listings, host, false);
        }

        /** A worker that does not name its host either. */
        Worker(String id, int slots, Instant seenAt, boolean isStopped, List<Integer> partitions, List<Listing> listings) {
            this(id, slots, seenAt, isStopped, partitions, listings, null);
        }

        private boolean isAtWork(Instant now) {
            return !isStopped && seenAt.isAfter(now.minus(FactorySlots.WORKER_SILENCE));
        }

        private Worker within(KnownPartitions known) {
            return partitions == null ? this
                    : new Worker(id, slots, seenAt, isStopped, partitions.stream().filter(known::has).toList(), listings, host,
                            makesImages);
        }
    }

    /** Every worker that is not forgotten. None of them: no worker ever reported, and there is no gate. */
    record Workers(List<Worker> all) {

        /** Without the partitions that the topic does not have any more. All of them when the broker did not say. */
        Workers within(KnownPartitions known) {
            return known.isKnown() ? new Workers(all.stream().map(worker -> worker.within(known)).toList()) : this;
        }
    }

    /**
     * A command that is open in the database.
     *
     * @param id          the run, or the attempt of a check
     * @param repository  null for a run that names none
     * @param partition   the partition it was sent to, or null when it went by its key
     * @param isPastLimit whether it had no news for the hold limit
     * @param isHandover  whether it is a finished build whose item did not go on yet
     * @param place       the hosts that can read this finished build ({@link HostPlace}), or null for any
     */
    record Holder(String id, UUID repository, Integer partition, boolean isPastLimit, boolean isHandover, String place) {

        Holder(String id, UUID repository, Integer partition, boolean isPastLimit, boolean isHandover) {
            this(id, repository, partition, isPastLimit, isHandover, null);
        }
    }

    /** Whose slot an open command takes. */
    private enum Place { IN_A_LIST, ON_ITS_WAY, ON_ITS_HOST, OF_AN_ABSENT_WORKER, IN_THE_TOTAL, NOWHERE }

    /** What a listing says of an open command, the strongest first. */
    private enum Claim { AT_WORK, ORPHAN, LEFT, NEVER_LISTED }

    private final Instant now;

    /** The workers whose status counts, by id. */
    private final Map<String, Worker> atWork = new HashMap<>();

    /** The partitions of each worker that gives slots. */
    private final Map<String, List<Integer>> giving;

    /** Who reads a partition now. */
    private final Map<Integer, String> owners = new HashMap<>();

    /** The strongest listing of each id ({@link Claim}), and the newest of two equal ones. */
    private final Map<String, Listing> strongest = new HashMap<>();

    private final Map<String, Claim> claims = new HashMap<>();

    /** The hosts of the workers that listed an id last and do not work now. */
    private final Map<String, Set<String>> hostsOfOrphans = new HashMap<>();

    /** The hosts of the workers that take builds, one that has no partition now included. */
    private final Set<String> hosts;

    /** The place of each finished build that only some of those hosts can read. */
    private final List<String> onTheirHosts = new ArrayList<>();

    /** The host of each open run of a worker that does not work now, when another host takes builds. */
    private final List<String> ofAbsentWorkers = new ArrayList<>();

    /** The finished builds. They are in no worker's list for the count. */
    private final Set<String> finished = new HashSet<>();

    private final Map<String, Integer> sent = new HashMap<>();

    private final Map<String, Integer> reserved = new HashMap<>();

    private final Map<UUID, Integer> byRepository = new HashMap<>();

    private long unplaced;

    private SlotCount(Workers workers, Instant now) {
        this.now = now;
        workers.all().stream().filter(worker -> worker.isAtWork(now)).forEach(worker -> atWork.put(worker.id(), worker));
        this.giving = SlotGivers.partitionsOf(atWork.values());
        this.hosts = atWork.values().stream().filter(worker -> worker.slots() > 0).map(Worker::host).filter(Objects::nonNull)
                .collect(Collectors.toUnmodifiableSet());
        giving.forEach((id, partitions) -> partitions.forEach(partition -> owners.put(partition, id)));
        for (Worker worker : workers.all()) {
            for (Listing listing : worker.listings()) {
                Claim claim = claimOf(worker, listing);
                keep(listing, claim);
                if (claim == Claim.ORPHAN) {
                    hostsOfOrphans.computeIfAbsent(listing.holdId(), id -> new HashSet<>()).add(worker.host());
                }
            }
        }
    }

    static FactorySlots.Usage of(Workers workers, List<Holder> open, Instant now) {
        SlotCount count = new SlotCount(workers, now);
        open.forEach(count::add);
        return count.usage(!workers.all().isEmpty());
    }

    /**
     * The runs whose slot was given back although they are still open after the limit. The bell names these and no others, so
     * it cannot say of a run that counts that it does not.
     */
    static Set<String> pastTheLimit(Workers workers, List<Holder> open, Instant now) {
        SlotCount count = new SlotCount(workers, now);
        return open.stream().filter(holder -> holder.isPastLimit() && count.placeOf(holder) == Place.NOWHERE).map(Holder::id)
                .collect(Collectors.toSet());
    }

    private Claim claimOf(Worker worker, Listing listing) {
        if (!listing.isHeld()) {
            return Claim.LEFT;
        }
        return atWork.containsKey(worker.id()) && !lostItsPartitions(worker) ? Claim.AT_WORK : Claim.ORPHAN;
    }

    /**
     * It says that it reads partitions, and workers seen later have them all: it was killed, and its last status still counts.
     * A worker in a drain names none, so its runs stay its own.
     */
    private boolean lostItsPartitions(Worker worker) {
        return worker.slots() > 0 && worker.partitions() != null && !worker.partitions().isEmpty() && !giving.containsKey(worker.id());
    }

    private void keep(Listing listing, Claim claim) {
        Listing known = strongest.get(listing.holdId());
        int order = known == null ? -1 : claim.compareTo(claims.get(listing.holdId()));
        if (order < 0 || order == 0 && listing.seenAt().isAfter(known.seenAt())) {
            strongest.put(listing.holdId(), listing);
            claims.put(listing.holdId(), claim);
        }
    }

    private void add(Holder holder) {
        if (holder.isHandover()) {
            finished.add(holder.id());
        }
        Place place = placeOf(holder);
        if (place == Place.NOWHERE) {
            return;
        }
        byRepository.merge(holder.repository(), 1, Integer::sum);
        if (place == Place.IN_THE_TOTAL) {
            unplaced++;
        } else if (place == Place.ON_ITS_HOST) {
            onTheirHosts.add(holder.place());
        } else if (place == Place.OF_AN_ABSENT_WORKER) {
            ofAbsentWorkers.add(hostOfOrphan(holder.id()));
        } else if (place == Place.ON_ITS_WAY) {
            sent.merge(owners.get(holder.partition()), 1, Integer::sum);
        }
    }

    private Place placeOf(Holder holder) {
        if (holder.isHandover()) {
            boolean isForSome = !isReadByAll(hosts, holder.place()) && readers(holder.place()).findAny().isPresent();
            return isForSome ? Place.ON_ITS_HOST : Place.IN_THE_TOTAL;
        }
        Claim claim = claims.getOrDefault(holder.id(), Claim.NEVER_LISTED);
        if (claim == Claim.AT_WORK) {
            return Place.IN_A_LIST;
        }
        if (claim == Claim.LEFT) {
            Instant left = strongest.get(holder.id()).seenAt();
            return now.isBefore(left.plus(FactorySlots.HANDOVER_LIMIT)) ? Place.IN_THE_TOTAL : Place.NOWHERE;
        }
        if (holder.isPastLimit()) {
            return Place.NOWHERE;
        }
        if (claim == Claim.ORPHAN && !isReadByAll(hosts, hostOfOrphan(holder.id()))) {
            return Place.OF_AN_ABSENT_WORKER;
        }
        return claim == Claim.NEVER_LISTED && holder.partition() != null && owners.containsKey(holder.partition())
                ? Place.ON_ITS_WAY : Place.IN_THE_TOTAL;
    }

    /** Null when a worker did not say it, or when two hosts are possible. */
    private String hostOfOrphan(String id) {
        Set<String> of = hostsOfOrphans.get(id);
        return of.size() == 1 ? of.iterator().next() : null;
    }

    /** Whether it does not matter to which worker a command for this build goes. A worker without a host is in no such set. */
    private static boolean isReadByAll(Set<String> hosts, String place) {
        return hosts.stream().allMatch(host -> HostPlace.admits(place, host));
    }

    /** The workers that give slots and can read a build of this place. */
    private Stream<String> readers(String place) {
        return giving.keySet().stream().filter(id -> HostPlace.admits(place, atWork.get(id).host()));
    }


    private FactorySlots.Usage usage(boolean isGated) {
        ofAbsentWorkers.forEach(host -> mostFree(host).ifPresent(id -> sent.merge(id, 1, Integer::sum)));
        // The name of a host sorts after the arm alone. It has fewer workers to choose from, so it goes first.
        onTheirHosts.stream().sorted(Comparator.reverseOrder())
                .forEach(place -> mostFree(place).ifPresent(id -> reserved.merge(id, 1, Integer::sum)));
        List<WorkerLoad> loads = giving.keySet().stream().sorted().map(this::loadOf).toList();
        long capacity = loads.stream().mapToLong(WorkerLoad::slots).sum();
        long inUse = unplaced + loads.stream().mapToLong(WorkerLoad::taken).sum();
        return new FactorySlots.Usage(isGated, capacity, Math.toIntExact(inUse), unplaced, byRepository, now, loads, takers(), Set.of());
    }

    /** The workers that take builds, one that has no partition now included. */
    private Set<SlotNeeds.Taker> takers() {
        return atWork.values().stream().filter(worker -> worker.slots() > 0)
                .map(worker -> new SlotNeeds.Taker(worker.host(), worker.makesImages())).collect(Collectors.toUnmodifiableSet());
    }

    /** By the free slots and not by the room: a slot whose thread is about to end is as good for a check that comes later. */
    private Optional<String> mostFree(String place) {
        return readers(place).map(this::loadOf).max(Comparator.comparingInt(WorkerLoad::free).thenComparing(WorkerLoad.MOST_ROOM))
                .map(WorkerLoad::workerId);
    }

    private WorkerLoad loadOf(String id) {
        Worker worker = atWork.get(id);
        List<String> listed = worker.listings().stream().filter(Listing::isHeld).map(Listing::holdId).toList();
        int ended = Math.toIntExact(listed.stream().filter(finished::contains).count());
        return new WorkerLoad(id, worker.slots(), giving.get(id), listed.size(), ended, sent.getOrDefault(id, 0), worker.host(),
                reserved.getOrDefault(id, 0), worker.makesImages());
    }
}
