package com.sprintwise.raptor;

import com.sprintwise.gtfs.time.ServiceTime;
import com.sprintwise.index.GtfsIndex;
import com.sprintwise.model.FeedScopedId;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Selects legal trip occurrences within one pattern and propagates their rides downstream.
 * This is a single-pattern primitive: it performs no rounds, transfers, or network search.
 *
 * <p>Times are compared as epoch seconds: each candidate service date's GTFS time
 * zero (local noon minus twelve hours, per {@code ServiceTimeResolver}) is resolved
 * once and cached, so the inner loop is integer arithmetic. Active-service sets are
 * cached the same way; both caches are safe because the network is immutable.</p>
 */
public final class RaptorPatternScanner {

    /** Scan every trip in the pattern. */
    public static final int ANY_TRIP = -1;

    private static final Comparator<RaptorRide> RIDE_ORDER =
        Comparator.comparing(RaptorRide::arrivalInstant)
            .thenComparing(RaptorRide::departureInstant)
            .thenComparing(RaptorRide::tripId)
            .thenComparing(RaptorRide::serviceDate)
            .thenComparingInt(RaptorRide::alightingStopPosition)
            .thenComparingInt(RaptorRide::boardingStopPosition);

    private final RaptorNetwork network;
    private final ConcurrentHashMap<FeedDate, Long> serviceDayZeroEpoch = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<FeedDate, Set<FeedScopedId>> activeServices =
        new ConcurrentHashMap<>();

    public RaptorPatternScanner(RaptorNetwork network) {
        this.network = Objects.requireNonNull(network, "network");
    }

    /**
     * Returns at most one earliest legal ride for each downstream pattern position.
     *
     * <p>The boarding stop may occur more than once; every matching, pickup-enabled
     * position is considered. A valid compact stop that is absent from the pattern
     * returns an immutable empty list. Invalid compact indexes are argument errors.</p>
     *
     * <p>For {@code B} matching boarding positions, {@code T} pattern trips,
     * {@code D} overlapping service dates, and {@code L} pattern stops, the worst-case
     * scan is {@code O(B*T*D*L)} and never scans trips outside this pattern.</p>
     */
    public List<RaptorRide> scan(
        int patternIndex,
        int boardingStopIndex,
        Instant earliestBoardingInstant
    ) {
        return scan(patternIndex, boardingStopIndex, earliestBoardingInstant, ANY_TRIP);
    }

    /**
     * Like {@link #scan(int, int, Instant)}, but when {@code onlyTripIndex} is not
     * {@link #ANY_TRIP} only that trip is considered (used for GTFS timed transfers).
     */
    public List<RaptorRide> scan(
        int patternIndex,
        int boardingStopIndex,
        Instant earliestBoardingInstant,
        int onlyTripIndex
    ) {
        Objects.requireNonNull(earliestBoardingInstant, "earliestBoardingInstant");
        requireIndex(patternIndex, network.patterns().size(), "pattern");
        requireIndex(boardingStopIndex, network.stops().size(), "stop");
        if (onlyTripIndex != ANY_TRIP) {
            requireIndex(onlyTripIndex, network.trips().size(), "trip");
        }

        RaptorTripPattern pattern = network.pattern(patternIndex);
        int[] boardingPositions = boardingPositions(pattern, boardingStopIndex);
        if (boardingPositions.length == 0 || pattern.tripCount() == 0) {
            return List.of();
        }

        // A departure at whole second s is "not before" the query iff s >= ceil(query).
        long threshold = earliestBoardingInstant.getEpochSecond()
            + (earliestBoardingInstant.getNano() == 0 ? 0 : 1);

        String feedId = network.trip(pattern.tripIndexAt(0)).feedId();
        RaptorFeedContext feedContext = network.feedContext(feedId).orElseThrow(() ->
            new IllegalStateException("Missing RAPTOR feed context for " + feedId)
        );
        GtfsIndex sourceIndex = feedContext.sourceIndex();
        List<LocalDate> serviceDates = sourceIndex.serviceDateCandidates(earliestBoardingInstant);
        int dateCount = serviceDates.size();
        long[] zeroEpochs = new long[dateCount];
        List<Set<FeedScopedId>> activeByDate = new ArrayList<>(dateCount);
        for (int dateIndex = 0; dateIndex < dateCount; dateIndex++) {
            var key = new FeedDate(feedId, serviceDates.get(dateIndex));
            zeroEpochs[dateIndex] = serviceDayZeroEpoch.computeIfAbsent(key, ignored ->
                sourceIndex.resolveServiceTime(new ServiceTime(key.serviceDate(), 0)).getEpochSecond()
            );
            activeByDate.add(activeServices.computeIfAbsent(key, ignored ->
                sourceIndex.activeServiceIds(key.serviceDate())
            ));
        }

        var best = new Best(pattern.stopCount());
        for (int timetablePosition = 0; timetablePosition < pattern.tripCount(); timetablePosition++) {
            int tripIndex = pattern.tripIndexAt(timetablePosition);
            if (onlyTripIndex != ANY_TRIP && tripIndex != onlyTripIndex) {
                continue;
            }
            RaptorTripSchedule trip = network.trip(tripIndex);
            for (int dateIndex = 0; dateIndex < dateCount; dateIndex++) {
                if (!activeByDate.get(dateIndex).contains(trip.serviceId())) {
                    continue;
                }
                scanTripOccurrence(
                    pattern,
                    trip,
                    boardingPositions,
                    dateIndex,
                    zeroEpochs[dateIndex],
                    serviceDates.get(dateIndex),
                    threshold,
                    best
                );
            }
        }

        var results = new ArrayList<RaptorRide>();
        for (int position = 0; position < pattern.stopCount(); position++) {
            if (best.trip[position] == null) {
                continue;
            }
            RaptorTripSchedule trip = best.trip[position];
            int boardingPosition = best.boardingPosition[position];
            results.add(new RaptorRide(
                pattern.index(),
                trip.index(),
                trip.id(),
                trip.routeId(),
                trip.serviceId(),
                best.serviceDate[position],
                pattern.stopIndexAt(boardingPosition),
                boardingPosition,
                pattern.stopIndexAt(position),
                position,
                trip.rawDepartureSecondsAt(boardingPosition),
                trip.rawArrivalSecondsAt(position),
                Instant.ofEpochSecond(best.departureEpoch[position]),
                Instant.ofEpochSecond(best.arrivalEpoch[position])
            ));
        }
        results.sort(RIDE_ORDER);
        return List.copyOf(results);
    }

    private static void scanTripOccurrence(
        RaptorTripPattern pattern,
        RaptorTripSchedule trip,
        int[] boardingPositions,
        int dateIndex,
        long zeroEpoch,
        LocalDate serviceDate,
        long threshold,
        Best best
    ) {
        for (int boardingPosition : boardingPositions) {
            int departureSeconds = trip.rawDepartureSecondsAt(boardingPosition);
            if (departureSeconds == RaptorTripSchedule.MISSING_TIME) {
                continue;
            }
            long departureEpoch = zeroEpoch + departureSeconds;
            if (departureEpoch < threshold) {
                continue;
            }
            for (
                int alightingPosition = boardingPosition + 1;
                alightingPosition < pattern.stopCount();
                alightingPosition++
            ) {
                if (!pattern.dropOffTypeAt(alightingPosition).allowsOrdinaryUse()) {
                    continue;
                }
                int arrivalSeconds = trip.rawArrivalSecondsAt(alightingPosition);
                if (arrivalSeconds == RaptorTripSchedule.MISSING_TIME) {
                    continue;
                }
                best.offer(
                    alightingPosition,
                    zeroEpoch + arrivalSeconds,
                    departureEpoch,
                    trip,
                    serviceDate,
                    boardingPosition
                );
            }
        }
    }

    private static int[] boardingPositions(RaptorTripPattern pattern, int boardingStopIndex) {
        int count = 0;
        int[] positions = new int[pattern.stopCount()];
        for (int position = 0; position < pattern.stopCount(); position++) {
            if (pattern.stopIndexAt(position) == boardingStopIndex
                && pattern.pickupTypeAt(position).allowsOrdinaryUse()) {
                positions[count++] = position;
            }
        }
        return java.util.Arrays.copyOf(positions, count);
    }

    private static void requireIndex(int index, int size, String type) {
        if (index < 0 || index >= size) {
            throw new IllegalArgumentException("Unknown RAPTOR " + type + " index " + index);
        }
    }

    /** Per-position incumbent, compared in exactly {@link #RIDE_ORDER}'s order. */
    private static final class Best {
        final long[] arrivalEpoch;
        final long[] departureEpoch;
        final RaptorTripSchedule[] trip;
        final LocalDate[] serviceDate;
        final int[] boardingPosition;

        Best(int size) {
            arrivalEpoch = new long[size];
            departureEpoch = new long[size];
            trip = new RaptorTripSchedule[size];
            serviceDate = new LocalDate[size];
            boardingPosition = new int[size];
        }

        void offer(
            int position,
            long arrival,
            long departure,
            RaptorTripSchedule candidateTrip,
            LocalDate candidateDate,
            int candidateBoarding
        ) {
            if (trip[position] != null && !better(
                position, arrival, departure, candidateTrip, candidateDate, candidateBoarding
            )) {
                return;
            }
            arrivalEpoch[position] = arrival;
            departureEpoch[position] = departure;
            trip[position] = candidateTrip;
            serviceDate[position] = candidateDate;
            boardingPosition[position] = candidateBoarding;
        }

        private boolean better(
            int position,
            long arrival,
            long departure,
            RaptorTripSchedule candidateTrip,
            LocalDate candidateDate,
            int candidateBoarding
        ) {
            if (arrival != arrivalEpoch[position]) {
                return arrival < arrivalEpoch[position];
            }
            if (departure != departureEpoch[position]) {
                return departure < departureEpoch[position];
            }
            int byTrip = candidateTrip.id().compareTo(trip[position].id());
            if (byTrip != 0) {
                return byTrip < 0;
            }
            int byDate = candidateDate.compareTo(serviceDate[position]);
            if (byDate != 0) {
                return byDate < 0;
            }
            return candidateBoarding < boardingPosition[position];
        }
    }

    private record FeedDate(String feedId, LocalDate serviceDate) {}
}
