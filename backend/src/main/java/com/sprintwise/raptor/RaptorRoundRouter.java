package com.sprintwise.raptor;

import com.sprintwise.model.FeedScopedId;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.TreeMap;

/**
 * Time-only RAPTOR rounds with access, transfer, and egress walks.
 *
 * <p>Each stop keeps two best arrivals: by vehicle ({@code RIDE}) and on foot
 * ({@code ACCESS}/{@code TRANSFER}). Round N boards from the labels improved in
 * round N-1:</p>
 * <ul>
 *   <li>an on-foot label boards with no extra slack;</li>
 *   <li>a vehicle label boards at the same stop after that stop's reboarding slack
 *   (zero unless GTFS sets one), or immediately onto a GTFS timed-transfer trip.</li>
 * </ul>
 * <p>After the rides of round N, every stop whose vehicle arrival improved may take
 * one transfer edge. Walks never chain: a transfer starts only from a ride, and an
 * egress walk starts only from a ride. Only strictly earlier arrivals create new
 * states; ties keep fewer boardings and then a deterministic order.</p>
 *
 * <p>States that arrive no earlier than the best destination arrival already found
 * are pruned (target pruning); the destination answer is unaffected.</p>
 *
 * <p>With {@link RaptorTransferGraph#none(int)} and exact-stop requests this is
 * the Stage 2 behavior: same-stop reboarding with zero slack and no walks.</p>
 */
public final class RaptorRoundRouter {

    private static final Comparator<RaptorLabel> LABEL_ORDER =
        Comparator.comparing(RaptorLabel::arrivalInstant)
            .thenComparingInt(RaptorLabel::round)
            .thenComparing(
                RaptorRoundRouter::incomingDeparture,
                Comparator.nullsFirst(Comparator.naturalOrder())
            )
            .thenComparing(
                RaptorRoundRouter::incomingTripId,
                Comparator.nullsFirst(Comparator.naturalOrder())
            )
            .thenComparing(
                RaptorRoundRouter::previousStopId,
                Comparator.nullsFirst(Comparator.naturalOrder())
            )
            .thenComparing(
                RaptorRoundRouter::serviceDate,
                Comparator.nullsFirst(Comparator.naturalOrder())
            )
            .thenComparingInt(RaptorRoundRouter::patternIndex)
            .thenComparingInt(RaptorRoundRouter::boardingStopPosition)
            .thenComparingInt(RaptorRoundRouter::alightingStopPosition)
            .thenComparingInt(RaptorLabel::stopIndex);

    private final RaptorNetwork network;
    private final RaptorTransferGraph transfers;
    private final RaptorPatternScanner patternScanner;
    private final boolean targetPruning;

    public RaptorRoundRouter(RaptorNetwork network) {
        this(network, RaptorTransferGraph.none(network.stops().size()));
    }

    public RaptorRoundRouter(RaptorNetwork network, RaptorTransferGraph transfers) {
        this(network, transfers, true);
    }

    /** {@code targetPruning=false} is for verification only: it must give identical answers, just slower. */
    public RaptorRoundRouter(RaptorNetwork network, RaptorTransferGraph transfers, boolean targetPruning) {
        this.targetPruning = targetPruning;
        this.network = Objects.requireNonNull(network, "network");
        this.transfers = Objects.requireNonNull(transfers, "transfers");
        if (transfers.stopCount() != network.stops().size()) {
            throw new IllegalArgumentException("Transfer graph does not match the RAPTOR network");
        }
        this.patternScanner = new RaptorPatternScanner(network);
    }

    public RaptorNetwork network() {
        return network;
    }

    public RaptorTransferGraph transfers() {
        return transfers;
    }

    /**
     * Exact-stop search: earliest arrival at {@code destination} using at most
     * {@code maxRounds} boarded trips, walking only along transfer edges.
     */
    public RaptorSearchResult route(
        FeedScopedId origin,
        FeedScopedId destination,
        Instant departureInstant,
        int maxRounds
    ) {
        return route(origin, destination, departureInstant, maxRounds, RaptorRequest.DEFAULT_WALK_SPEED);
    }

    public RaptorSearchResult route(
        FeedScopedId origin,
        FeedScopedId destination,
        Instant departureInstant,
        int maxRounds,
        double walkSpeedMetersPerSecond
    ) {
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(destination, "destination");
        Objects.requireNonNull(departureInstant, "departureInstant");
        if (maxRounds <= 0) {
            throw new IllegalArgumentException("maxRounds must be positive");
        }
        return route(RaptorRequest.exactStops(
            origin,
            requireStopIndex(origin, "origin"),
            destination,
            requireStopIndex(destination, "destination"),
            departureInstant,
            maxRounds,
            walkSpeedMetersPerSecond
        ));
    }

    public RaptorSearchResult route(RaptorRequest request) {
        Objects.requireNonNull(request, "request");
        var state = new SearchState(request, targetPruning);

        NavigableMap<Integer, RaptorLabel> accessLabels = new TreeMap<>();
        for (RaptorAccess access : request.accesses()) {
            requireStop(access.stopIndex(), "access");
            RaptorLabel label = RaptorLabel.access(
                network.stop(access.stopIndex()).id(),
                request.departureInstant(),
                access
            );
            accessLabels.merge(access.stopIndex(), label, RaptorRoundRouter::preferred);
        }
        for (RaptorEgress egress : request.egresses()) {
            requireStop(egress.stopIndex(), "egress");
        }
        accessLabels.forEach(state.bestWalk::put);

        var rounds = new ArrayList<RaptorRound>();
        rounds.add(new RaptorRound(0, accessLabels, 0));
        state.considerDestination(accessLabels.values());

        NavigableMap<Integer, RaptorLabel> previousRides = new TreeMap<>();
        NavigableMap<Integer, RaptorLabel> previousWalks = accessLabels;
        if (!state.destinationReachedAtRoundZeroOnly()) {
            for (int roundNumber = 1; roundNumber <= request.maxRounds(); roundNumber++) {
                RoundScan scan = scanRound(roundNumber, previousRides, previousWalks, state);
                scan.rides().forEach(state.bestRide::put);
                NavigableMap<Integer, RaptorLabel> walks = relaxTransfers(scan.rides(), state);
                walks.forEach(state.bestWalk::put);
                rounds.add(new RaptorRound(roundNumber, scan.rides(), walks, scan.patternScanCount()));
                state.considerDestination(scan.rides().values());
                state.considerDestination(walks.values());
                if (scan.rides().isEmpty() && walks.isEmpty()) {
                    break;
                }
                previousRides = scan.rides();
                previousWalks = walks;
            }
        }

        return new RaptorSearchResult(
            request,
            rounds,
            state.bestRide,
            state.bestWalk,
            state.destinationLabel,
            state.destinationEgress
        );
    }

    private RoundScan scanRound(
        int roundNumber,
        NavigableMap<Integer, RaptorLabel> previousRides,
        NavigableMap<Integer, RaptorLabel> previousWalks,
        SearchState state
    ) {
        var candidates = new TreeMap<Integer, RaptorLabel>();
        var scannedStates = new HashSet<ScanState>();
        int[] scanCount = {0};

        for (RaptorLabel walk : previousWalks.values()) {
            scanFrom(walk, walk.arrivalInstant(), RaptorPatternScanner.ANY_TRIP,
                roundNumber, state, candidates, scannedStates, scanCount);
        }
        for (RaptorLabel ride : previousRides.values()) {
            int slack = reboardSeconds(ride.stopIndex(), state.request);
            scanFrom(ride, ride.arrivalInstant().plusSeconds(slack), RaptorPatternScanner.ANY_TRIP,
                roundNumber, state, candidates, scannedStates, scanCount);
            int[] timedTrips = transfers.timedTransferTargets(
                ride.stopIndex(),
                ride.incomingRideOrNull().tripIndex()
            );
            for (int toTrip : timedTrips) {
                scanFrom(ride, ride.arrivalInstant(), toTrip,
                    roundNumber, state, candidates, scannedStates, scanCount);
            }
        }
        return new RoundScan(candidates, scanCount[0]);
    }

    private void scanFrom(
        RaptorLabel predecessor,
        Instant earliestBoarding,
        int onlyTrip,
        int roundNumber,
        SearchState state,
        TreeMap<Integer, RaptorLabel> candidates,
        HashSet<ScanState> scannedStates,
        int[] scanCount
    ) {
        int stopIndex = predecessor.stopIndex();
        int[] patternIndexes = onlyTrip == RaptorPatternScanner.ANY_TRIP
            ? network.patternIndexArrayForStop(stopIndex)
            : new int[] {network.trip(onlyTrip).patternIndex()};
        for (int patternIndex : patternIndexes) {
            if (!scannedStates.add(new ScanState(patternIndex, stopIndex, earliestBoarding, onlyTrip))) {
                continue;
            }
            scanCount[0]++;
            for (RaptorRide ride : patternScanner.scan(patternIndex, stopIndex, earliestBoarding, onlyTrip)) {
                if (state.cannotImproveDestination(ride.arrivalInstant())) {
                    continue;
                }
                int reachedStopIndex = ride.alightingStopIndex();
                RaptorLabel previousBest = state.bestRide.get(reachedStopIndex);
                if (previousBest != null
                    && !ride.arrivalInstant().isBefore(previousBest.arrivalInstant())) {
                    continue;
                }
                var candidate = RaptorLabel.reached(
                    reachedStopIndex,
                    network.stop(reachedStopIndex).id(),
                    roundNumber,
                    ride,
                    predecessor
                );
                candidates.merge(reachedStopIndex, candidate, RaptorRoundRouter::preferred);
            }
        }
    }

    private NavigableMap<Integer, RaptorLabel> relaxTransfers(
        NavigableMap<Integer, RaptorLabel> rides,
        SearchState state
    ) {
        var walks = new TreeMap<Integer, RaptorLabel>();
        for (RaptorLabel ride : rides.values()) {
            for (RaptorTransfer transfer : transfers.transferArrayFrom(ride.stopIndex())) {
                int seconds = transferSeconds(transfer, state.request);
                Instant arrival = ride.arrivalInstant().plusSeconds(seconds);
                if (state.cannotImproveDestination(arrival)) {
                    continue;
                }
                int target = transfer.toStopIndex();
                RaptorLabel bestWalk = state.bestWalk.get(target);
                if (bestWalk != null && !arrival.isBefore(bestWalk.arrivalInstant())) {
                    continue;
                }
                RaptorLabel bestRide = state.bestRide.get(target);
                if (bestRide != null) {
                    int slack = reboardSeconds(target, state.request);
                    if (!arrival.isBefore(bestRide.arrivalInstant().plusSeconds(slack))) {
                        // Already boardable here at least as early, with no more boardings.
                        continue;
                    }
                }
                var candidate = RaptorLabel.transferred(
                    network.stop(target).id(),
                    transfer,
                    seconds,
                    ride
                );
                walks.merge(target, candidate, RaptorRoundRouter::preferred);
            }
        }
        return walks;
    }

    /** Same-stop reboarding: the stop's slack at the request's speed, never below the floor. */
    private int reboardSeconds(int stopIndex, RaptorRequest request) {
        return Math.max(
            request.walkSeconds(transfers.sameStopReboardMeters(stopIndex)),
            transfers.minimumTransferSeconds()
        );
    }

    /** A transfer walk: its meters at the request's speed plus fixed seconds, never below the floor. */
    private int transferSeconds(RaptorTransfer transfer, RaptorRequest request) {
        return Math.max(request.walkSeconds(transfer.footpath()), transfers.minimumTransferSeconds());
    }

    private static RaptorLabel preferred(RaptorLabel current, RaptorLabel candidate) {
        return LABEL_ORDER.compare(candidate, current) < 0 ? candidate : current;
    }

    private int requireStopIndex(FeedScopedId stopId, String role) {
        OptionalInt index = network.stopIndex(stopId);
        if (index.isEmpty()) {
            throw new IllegalArgumentException("Unknown RAPTOR " + role + " stop " + stopId);
        }
        return index.getAsInt();
    }

    private void requireStop(int stopIndex, String role) {
        if (stopIndex < 0 || stopIndex >= network.stops().size()) {
            throw new IllegalArgumentException("Unknown RAPTOR " + role + " stop index " + stopIndex);
        }
    }

    private static Instant incomingDeparture(RaptorLabel label) {
        return label.incomingRideOrNull() == null
            ? null
            : label.incomingRideOrNull().departureInstant();
    }

    private static FeedScopedId incomingTripId(RaptorLabel label) {
        return label.incomingRideOrNull() == null ? null : label.incomingRideOrNull().tripId();
    }

    private static FeedScopedId previousStopId(RaptorLabel label) {
        return label.predecessorOrNull() == null ? null : label.predecessorOrNull().stopId();
    }

    private static LocalDate serviceDate(RaptorLabel label) {
        return label.incomingRideOrNull() == null ? null : label.incomingRideOrNull().serviceDate();
    }

    private static int patternIndex(RaptorLabel label) {
        return label.incomingRideOrNull() == null ? -1 : label.incomingRideOrNull().patternIndex();
    }

    private static int boardingStopPosition(RaptorLabel label) {
        return label.incomingRideOrNull() == null
            ? -1
            : label.incomingRideOrNull().boardingStopPosition();
    }

    private static int alightingStopPosition(RaptorLabel label) {
        return label.incomingRideOrNull() == null
            ? -1
            : label.incomingRideOrNull().alightingStopPosition();
    }

    /** Mutable per-search bookkeeping; never escapes {@link #route(RaptorRequest)}. */
    private static final class SearchState {

        private final RaptorRequest request;
        private final TreeMap<Integer, RaptorLabel> bestRide = new TreeMap<>();
        private final TreeMap<Integer, RaptorLabel> bestWalk = new TreeMap<>();
        private final TreeMap<Integer, List<RaptorEgress>> egressesByStop = new TreeMap<>();
        private RaptorLabel destinationLabel;
        private RaptorEgress destinationEgress;
        private Instant destinationArrival;

        private final boolean pruning;

        private SearchState(RaptorRequest request, boolean pruning) {
            this.request = request;
            this.pruning = pruning;
            for (RaptorEgress egress : request.egresses()) {
                egressesByStop.computeIfAbsent(egress.stopIndex(), ignored -> new ArrayList<>())
                    .add(egress);
            }
        }

        /** Strictly earlier arrival wins; ties keep fewer boardings, then label order. */
        private void considerDestination(Iterable<RaptorLabel> labels) {
            for (RaptorLabel label : labels) {
                List<RaptorEgress> egresses = egressesByStop.get(label.stopIndex());
                if (egresses == null) {
                    continue;
                }
                for (RaptorEgress egress : egresses) {
                    if (egress.isWalk() && label.justWalked()) {
                        continue;
                    }
                    Instant arrival = label.arrivalInstant().plusSeconds(egress.durationSeconds());
                    if (destinationArrival == null || isBetter(arrival, label, egress)) {
                        destinationArrival = arrival;
                        destinationLabel = label;
                        destinationEgress = egress;
                    }
                }
            }
        }

        private boolean isBetter(Instant arrival, RaptorLabel label, RaptorEgress egress) {
            int byArrival = arrival.compareTo(destinationArrival);
            if (byArrival != 0) {
                return byArrival < 0;
            }
            if (label.round() != destinationLabel.round()) {
                return label.round() < destinationLabel.round();
            }
            if (label.kind() != destinationLabel.kind()) {
                return label.kind() == RaptorLabel.Kind.RIDE;
            }
            int byLabel = LABEL_ORDER.compare(label, destinationLabel);
            if (byLabel != 0) {
                return byLabel < 0;
            }
            return egress.durationSeconds() < destinationEgress.durationSeconds();
        }

        /**
         * Target pruning (Phase 4.5): an arrival no earlier than the best destination
         * arrival found in earlier rounds cannot lead to a better answer, because rides,
         * walks, and egress never move time backward, and a tie in a later round loses
         * to the earlier round. Such states are not created. This never changes the
         * destination answer; it only leaves fewer labels at stops that do not matter.
         */
        private boolean cannotImproveDestination(Instant arrival) {
            return pruning && destinationArrival != null && !arrival.isBefore(destinationArrival);
        }

        /**
         * A round-zero arrival needs no ride; no later round can beat an arrival at the
         * requested departure instant, so the search can stop (origin equals destination).
         */
        private boolean destinationReachedAtRoundZeroOnly() {
            return destinationArrival != null
                && destinationArrival.equals(request.departureInstant());
        }
    }

    private record ScanState(int patternIndex, int stopIndex, Instant earliestBoarding, int onlyTrip) {}

    private record RoundScan(
        NavigableMap<Integer, RaptorLabel> rides,
        int patternScanCount
    ) {}
}
