package com.sprintwise.raptor;

import com.sprintwise.model.FeedScopedId;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * The earliest known arrival at one compact stop, by one kind of move.
 *
 * <ul>
 *   <li>{@link Kind#ACCESS}: round zero; the rider started at, or walked to, the stop.</li>
 *   <li>{@link Kind#RIDE}: the rider alighted here; {@code round} counts boarded trips.</li>
 *   <li>{@link Kind#TRANSFER}: the rider alighted at the predecessor's stop in the same
 *   round and walked here, so the next move must be a ride.</li>
 * </ul>
 *
 * <p>This is the plan's {@code didWeJustWalk} flag made structural: ACCESS and
 * TRANSFER labels just walked; RIDE labels did not.</p>
 */
public final class RaptorLabel {

    public enum Kind { ACCESS, RIDE, TRANSFER }

    private final int stopIndex;
    private final FeedScopedId stopId;
    private final Instant arrivalInstant;
    private final int round;
    private final Kind kind;
    private final RaptorAccess access;
    private final RaptorRide incomingRide;
    private final RaptorTransfer incomingTransfer;
    private final int transferSeconds;
    private final RaptorLabel predecessor;

    private RaptorLabel(
        int stopIndex,
        FeedScopedId stopId,
        Instant arrivalInstant,
        int round,
        Kind kind,
        RaptorAccess access,
        RaptorRide incomingRide,
        RaptorTransfer incomingTransfer,
        int transferSeconds,
        RaptorLabel predecessor
    ) {
        if (stopIndex < 0) {
            throw new IllegalArgumentException("RAPTOR stop index must not be negative");
        }
        if (round < 0) {
            throw new IllegalArgumentException("RAPTOR round must not be negative");
        }
        this.stopIndex = stopIndex;
        this.stopId = Objects.requireNonNull(stopId, "stopId");
        this.arrivalInstant = Objects.requireNonNull(arrivalInstant, "arrivalInstant");
        this.round = round;
        this.kind = Objects.requireNonNull(kind, "kind");
        this.access = access;
        this.incomingRide = incomingRide;
        this.incomingTransfer = incomingTransfer;
        this.transferSeconds = transferSeconds;
        this.predecessor = predecessor;

        switch (kind) {
            case ACCESS -> validateAccess();
            case RIDE -> validateRide();
            case TRANSFER -> validateTransfer();
        }
    }

    private void validateAccess() {
        if (round != 0 || incomingRide != null || incomingTransfer != null || predecessor != null) {
            throw new IllegalArgumentException("Round-zero labels cannot have a ride or predecessor");
        }
        if (access == null || access.stopIndex() != stopIndex) {
            throw new IllegalArgumentException("An access label requires an access to its stop");
        }
    }

    private void validateRide() {
        if (round == 0 || incomingRide == null || predecessor == null) {
            throw new IllegalArgumentException("Transit labels require a ride and predecessor");
        }
        if (incomingRide.alightingStopIndex() != stopIndex) {
            throw new IllegalArgumentException("Incoming ride must alight at the label stop");
        }
        if (!incomingRide.arrivalInstant().equals(arrivalInstant)) {
            throw new IllegalArgumentException("Incoming ride arrival must equal label arrival");
        }
        if (predecessor.round() + 1 != round) {
            throw new IllegalArgumentException("A ride label must follow the preceding round");
        }
        if (incomingRide.boardingStopIndex() != predecessor.stopIndex()) {
            throw new IllegalArgumentException("Incoming ride must board at the predecessor stop");
        }
        if (incomingRide.departureInstant().isBefore(predecessor.arrivalInstant())) {
            throw new IllegalArgumentException("Incoming ride departs before its predecessor arrives");
        }
    }

    private void validateTransfer() {
        if (incomingTransfer == null || predecessor == null || incomingRide != null) {
            throw new IllegalArgumentException("A transfer label requires a transfer and predecessor");
        }
        if (predecessor.kind() != Kind.RIDE || predecessor.round() != round) {
            throw new IllegalArgumentException(
                "A transfer walk must follow a ride in the same round (no walk-to-walk)"
            );
        }
        if (incomingTransfer.fromStopIndex() != predecessor.stopIndex()
            || incomingTransfer.toStopIndex() != stopIndex) {
            throw new IllegalArgumentException("Transfer must connect the predecessor stop to this stop");
        }
        if (transferSeconds < 0
            || !predecessor.arrivalInstant().plusSeconds(transferSeconds).equals(arrivalInstant)) {
            throw new IllegalArgumentException("Transfer arrival must equal alighting plus walk time");
        }
    }

    /** Exact-stop origin: available at the stop at the requested time. */
    static RaptorLabel origin(int stopIndex, FeedScopedId stopId, Instant departureInstant) {
        return access(stopId, departureInstant, RaptorAccess.atStop(stopIndex));
    }

    static RaptorLabel access(FeedScopedId stopId, Instant departureInstant, RaptorAccess access) {
        return new RaptorLabel(
            access.stopIndex(),
            stopId,
            departureInstant.plusSeconds(access.durationSeconds()),
            0,
            Kind.ACCESS,
            access,
            null,
            null,
            0,
            null
        );
    }

    static RaptorLabel reached(
        int stopIndex,
        FeedScopedId stopId,
        int round,
        RaptorRide incomingRide,
        RaptorLabel predecessor
    ) {
        return new RaptorLabel(
            stopIndex,
            stopId,
            incomingRide.arrivalInstant(),
            round,
            Kind.RIDE,
            null,
            incomingRide,
            null,
            0,
            predecessor
        );
    }

    static RaptorLabel transferred(
        FeedScopedId stopId,
        RaptorTransfer transfer,
        int transferSeconds,
        RaptorLabel predecessor
    ) {
        return new RaptorLabel(
            transfer.toStopIndex(),
            stopId,
            predecessor.arrivalInstant().plusSeconds(transferSeconds),
            predecessor.round(),
            Kind.TRANSFER,
            null,
            null,
            transfer,
            transferSeconds,
            predecessor
        );
    }

    public int stopIndex() {
        return stopIndex;
    }

    public FeedScopedId stopId() {
        return stopId;
    }

    public Instant arrivalInstant() {
        return arrivalInstant;
    }

    public int round() {
        return round;
    }

    public Kind kind() {
        return kind;
    }

    /** True for ACCESS and TRANSFER labels: the next move must be a ride. */
    public boolean justWalked() {
        return kind != Kind.RIDE;
    }

    public Optional<RaptorAccess> access() {
        return Optional.ofNullable(access);
    }

    public Optional<RaptorRide> incomingRide() {
        return Optional.ofNullable(incomingRide);
    }

    public Optional<RaptorTransfer> incomingTransfer() {
        return Optional.ofNullable(incomingTransfer);
    }

    /** Walking seconds of the incoming transfer, or zero. */
    public int transferSeconds() {
        return transferSeconds;
    }

    public Optional<RaptorLabel> predecessor() {
        return Optional.ofNullable(predecessor);
    }

    RaptorRide incomingRideOrNull() {
        return incomingRide;
    }

    RaptorLabel predecessorOrNull() {
        return predecessor;
    }
}
