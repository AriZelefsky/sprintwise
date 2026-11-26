package com.sprintwise.raptor;

import com.sprintwise.model.FeedScopedId;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.TreeMap;

/**
 * Immutable output of one time-only RAPTOR search.
 *
 * <p>The destination is reached through one of the request's egresses: the best
 * destination label is the stop label that egress leaves from, and the
 * destination arrival adds that egress's walking time.</p>
 */
public final class RaptorSearchResult {

    private final RaptorRequest request;
    private final List<RaptorRound> rounds;
    private final NavigableMap<Integer, RaptorLabel> bestLabelsByStopIndex;
    private final NavigableMap<FeedScopedId, RaptorLabel> bestLabelsByStopId;
    private final NavigableMap<Integer, RaptorLabel> bestRideLabels;
    private final NavigableMap<Integer, RaptorLabel> bestWalkLabels;
    private final RaptorLabel bestDestinationLabel;
    private final RaptorEgress destinationEgress;

    RaptorSearchResult(
        RaptorRequest request,
        List<RaptorRound> rounds,
        NavigableMap<Integer, RaptorLabel> bestRideLabels,
        NavigableMap<Integer, RaptorLabel> bestWalkLabels,
        RaptorLabel bestDestinationLabel,
        RaptorEgress destinationEgress
    ) {
        this.request = Objects.requireNonNull(request, "request");
        this.rounds = List.copyOf(rounds);
        this.bestRideLabels = Collections.unmodifiableNavigableMap(new TreeMap<>(bestRideLabels));
        this.bestWalkLabels = Collections.unmodifiableNavigableMap(new TreeMap<>(bestWalkLabels));
        if ((bestDestinationLabel == null) != (destinationEgress == null)) {
            throw new IllegalArgumentException("A destination label requires its egress");
        }
        if (destinationEgress != null && destinationEgress.stopIndex() != bestDestinationLabel.stopIndex()) {
            throw new IllegalArgumentException("Destination egress must leave from the label stop");
        }
        if (destinationEgress != null && destinationEgress.isWalk()
            && bestDestinationLabel.justWalked()) {
            throw new IllegalArgumentException("An egress walk cannot follow another walk");
        }
        this.bestDestinationLabel = bestDestinationLabel;
        this.destinationEgress = destinationEgress;

        var combined = new TreeMap<Integer, RaptorLabel>(this.bestWalkLabels);
        this.bestRideLabels.forEach((stop, ride) -> combined.merge(stop, ride, RaptorSearchResult::earlier));
        this.bestLabelsByStopIndex = Collections.unmodifiableNavigableMap(combined);
        var byId = new TreeMap<FeedScopedId, RaptorLabel>();
        combined.values().forEach(label -> byId.put(label.stopId(), label));
        this.bestLabelsByStopId = Collections.unmodifiableNavigableMap(byId);
    }

    /** Earliest arrival; ties keep fewer boardings, then the vehicle arrival. */
    private static RaptorLabel earlier(RaptorLabel walk, RaptorLabel ride) {
        int byTime = ride.arrivalInstant().compareTo(walk.arrivalInstant());
        if (byTime != 0) {
            return byTime < 0 ? ride : walk;
        }
        if (ride.round() != walk.round()) {
            return ride.round() < walk.round() ? ride : walk;
        }
        return ride;
    }

    public RaptorRequest request() {
        return request;
    }

    /** Present only for exact-stop requests. */
    public Optional<FeedScopedId> originStopId() {
        return request.origin();
    }

    /** Present only for exact-stop requests. */
    public Optional<FeedScopedId> destinationStopId() {
        return request.destination();
    }

    public Instant departureInstant() {
        return request.departureInstant();
    }

    public int maxRounds() {
        return request.maxRounds();
    }

    /** Includes round zero and every transit round actually attempted. */
    public List<RaptorRound> rounds() {
        return rounds;
    }

    /** Number of transit rounds actually attempted; round zero is not counted. */
    public int completedTransitRounds() {
        return rounds.size() - 1;
    }

    /** The earliest label of any kind at each reached stop. */
    public NavigableMap<Integer, RaptorLabel> bestLabelsByStopIndex() {
        return bestLabelsByStopIndex;
    }

    public Optional<RaptorLabel> bestLabel(int stopIndex) {
        return Optional.ofNullable(bestLabelsByStopIndex.get(stopIndex));
    }

    public Optional<RaptorLabel> bestLabel(FeedScopedId stopId) {
        return Optional.ofNullable(bestLabelsByStopId.get(stopId));
    }

    /** Earliest vehicle arrival (RIDE label) at a stop. */
    public Optional<RaptorLabel> bestRideLabel(int stopIndex) {
        return Optional.ofNullable(bestRideLabels.get(stopIndex));
    }

    /** Earliest on-foot arrival (ACCESS or TRANSFER label) at a stop. */
    public Optional<RaptorLabel> bestWalkLabel(int stopIndex) {
        return Optional.ofNullable(bestWalkLabels.get(stopIndex));
    }

    public Optional<RaptorLabel> bestDestinationLabel() {
        return Optional.ofNullable(bestDestinationLabel);
    }

    public Optional<RaptorEgress> destinationEgress() {
        return Optional.ofNullable(destinationEgress);
    }

    /** Arrival at the final destination, after any egress walk. */
    public Optional<Instant> destinationArrivalInstant() {
        return bestDestinationLabel == null
            ? Optional.empty()
            : Optional.of(bestDestinationLabel.arrivalInstant()
                .plusSeconds(destinationEgress.durationSeconds()));
    }

    public boolean destinationReachable() {
        return bestDestinationLabel != null;
    }

    public OptionalInt winningRound() {
        return bestDestinationLabel == null
            ? OptionalInt.empty()
            : OptionalInt.of(bestDestinationLabel.round());
    }
}
