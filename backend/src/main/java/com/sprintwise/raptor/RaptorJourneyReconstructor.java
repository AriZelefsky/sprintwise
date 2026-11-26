package com.sprintwise.raptor;

import com.sprintwise.model.FeedScopedId;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Converts a winning RAPTOR predecessor chain into chronological journey legs. */
public final class RaptorJourneyReconstructor {

    public Optional<RaptorJourney> reconstruct(RaptorSearchResult searchResult) {
        Objects.requireNonNull(searchResult, "searchResult");
        if (!searchResult.destinationReachable()) {
            return Optional.empty();
        }

        RaptorLabel destinationLabel = searchResult.bestDestinationLabel().orElseThrow();
        RaptorEgress egress = searchResult.destinationEgress().orElseThrow();
        var reversedLegs = new ArrayList<RaptorJourneyLeg>();
        if (egress.isWalk()) {
            Instant start = destinationLabel.arrivalInstant();
            reversedLegs.add(new RaptorWalkLeg(
                RaptorWalkLeg.Kind.EGRESS,
                destinationLabel.stopId(),
                null,
                egress.durationSeconds(),
                start,
                start.plusSeconds(egress.durationSeconds()),
                egress.footpath()
            ));
        }

        RaptorLabel cursor = destinationLabel;
        int expectedRound = searchResult.winningRound().orElseThrow();
        Set<RaptorLabel> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        while (cursor.kind() != RaptorLabel.Kind.ACCESS) {
            if (!visited.add(cursor)) {
                throw malformed("cycle in the predecessor chain");
            }
            if (cursor.round() != expectedRound) {
                throw malformed(
                    "expected round " + expectedRound + " but found " + cursor.round()
                );
            }
            RaptorLabel predecessor = cursor.predecessor().orElse(null);
            if (predecessor == null) {
                throw malformed("round " + cursor.round() + " has no predecessor");
            }
            if (cursor.kind() == RaptorLabel.Kind.TRANSFER) {
                RaptorTransfer transfer = cursor.incomingTransfer().orElseThrow();
                reversedLegs.add(new RaptorWalkLeg(
                    RaptorWalkLeg.Kind.TRANSFER,
                    predecessor.stopId(),
                    cursor.stopId(),
                    cursor.transferSeconds(),
                    predecessor.arrivalInstant(),
                    cursor.arrivalInstant(),
                    transfer.footpath()
                ));
                cursor = predecessor;
                continue;
            }

            RaptorRide ride = cursor.incomingRide().orElse(null);
            if (ride == null) {
                throw malformed("round " + cursor.round() + " has no incoming ride");
            }
            validateLink(predecessor, cursor, ride);
            reversedLegs.add(RaptorTransitLeg.from(ride, predecessor.stopId(), cursor.stopId()));
            cursor = predecessor;
            expectedRound--;
        }

        if (!visited.add(cursor)) {
            throw malformed("cycle in the predecessor chain");
        }
        if (expectedRound != 0) {
            throw malformed("predecessor chain does not terminate at round zero");
        }
        validateOrigin(searchResult, cursor);
        Collections.reverse(reversedLegs);
        RaptorAccess access = cursor.access().orElseThrow();
        if (access.isWalk()) {
            reversedLegs.addFirst(accessLeg(searchResult, cursor, access, reversedLegs));
        }
        return Optional.of(new RaptorJourney(searchResult, reversedLegs));
    }

    /**
     * The access walk is shown leaving as late as still catches the first boarded
     * trip (the rider waits at the origin, not on the platform). With no ride, it
     * leaves at the requested time.
     */
    private static RaptorWalkLeg accessLeg(
        RaptorSearchResult searchResult,
        RaptorLabel accessLabel,
        RaptorAccess access,
        List<RaptorJourneyLeg> following
    ) {
        Instant end = accessLabel.arrivalInstant();
        if (!following.isEmpty() && following.getFirst() instanceof RaptorTransitLeg firstRide) {
            end = firstRide.departureInstant();
        }
        Instant start = end.minusSeconds(access.durationSeconds());
        if (start.isBefore(searchResult.departureInstant())) {
            throw malformed("access walk would start before the requested departure");
        }
        FeedScopedId stopId = accessLabel.stopId();
        return new RaptorWalkLeg(
            RaptorWalkLeg.Kind.ACCESS,
            null,
            stopId,
            access.durationSeconds(),
            start,
            end,
            access.footpath()
        );
    }

    private static void validateLink(
        RaptorLabel predecessor,
        RaptorLabel reached,
        RaptorRide ride
    ) {
        if (predecessor.round() + 1 != reached.round()) {
            throw malformed("predecessor rounds are not consecutive");
        }
        if (ride.boardingStopIndex() != predecessor.stopIndex()) {
            throw malformed("incoming ride does not board at its predecessor stop");
        }
        if (ride.alightingStopIndex() != reached.stopIndex()) {
            throw malformed("incoming ride does not alight at its reached stop");
        }
        if (!ride.arrivalInstant().equals(reached.arrivalInstant())) {
            throw malformed("incoming ride arrival differs from its reached label");
        }
        if (ride.departureInstant().isBefore(predecessor.arrivalInstant())) {
            throw malformed("incoming ride departs before its predecessor arrival");
        }
    }

    private static void validateOrigin(
        RaptorSearchResult searchResult,
        RaptorLabel originLabel
    ) {
        if (originLabel.round() != 0) {
            throw malformed("predecessor chain does not terminate at round zero");
        }
        RaptorAccess access = originLabel.access().orElseThrow(() ->
            malformed("round-zero label has no access")
        );
        if (!searchResult.request().accesses().contains(access)) {
            throw malformed("predecessor chain terminates at the wrong origin stop");
        }
        searchResult.originStopId().ifPresent(origin -> {
            if (!originLabel.stopId().equals(origin)) {
                throw malformed("predecessor chain terminates at the wrong origin stop");
            }
        });
        Instant expected = searchResult.departureInstant().plusSeconds(access.durationSeconds());
        if (!originLabel.arrivalInstant().equals(expected)) {
            throw malformed("round-zero label does not match the requested departure time");
        }
        if (originLabel.incomingRide().isPresent() || originLabel.predecessor().isPresent()) {
            throw malformed("round-zero label contains an incoming edge");
        }
    }

    private static IllegalStateException malformed(String detail) {
        return new IllegalStateException("Malformed RAPTOR predecessor chain: " + detail);
    }
}
