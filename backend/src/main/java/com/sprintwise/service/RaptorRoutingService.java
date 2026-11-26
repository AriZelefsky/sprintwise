package com.sprintwise.service;

import com.sprintwise.index.GtfsIndex;
import com.sprintwise.model.FeedScopedId;
import com.sprintwise.raptor.RaptorJourneyReconstructor;
import com.sprintwise.raptor.RaptorNetwork;
import com.sprintwise.raptor.RaptorRequest;
import com.sprintwise.raptor.RaptorRoundRouter;
import com.sprintwise.raptor.RaptorSearchResult;
import com.sprintwise.raptor.RaptorTransferGraph;
import java.time.Instant;
import java.util.Objects;

/** Coordinates exact-stop RAPTOR search (with transfer walks) and journey reconstruction. */
public final class RaptorRoutingService {

    private final TransitFeedCatalog feeds;
    private final RaptorRoundRouter router;
    private final RaptorJourneyReconstructor reconstructor;
    private final double defaultWalkSpeed;

    /** Stage 2 behavior: no transfer edges, zero-slack same-stop reboarding. */
    public RaptorRoutingService(TransitFeedCatalog feeds, RaptorNetwork network) {
        this(
            feeds,
            network,
            RaptorTransferGraph.none(Objects.requireNonNull(network, "network").stops().size()),
            RaptorRequest.DEFAULT_WALK_SPEED
        );
    }

    public RaptorRoutingService(
        TransitFeedCatalog feeds,
        RaptorNetwork network,
        RaptorTransferGraph transfers,
        double defaultWalkSpeed
    ) {
        this.feeds = Objects.requireNonNull(feeds, "feeds");
        this.router = new RaptorRoundRouter(
            Objects.requireNonNull(network, "network"),
            Objects.requireNonNull(transfers, "transfers")
        );
        this.reconstructor = new RaptorJourneyReconstructor();
        this.defaultWalkSpeed = defaultWalkSpeed;
    }

    public RaptorRoutingOutcome route(
        FeedScopedId origin,
        FeedScopedId destination,
        Instant departureInstant,
        int maxRounds
    ) {
        return route(origin, destination, departureInstant, maxRounds, defaultWalkSpeed);
    }

    public RaptorRoutingOutcome route(
        FeedScopedId origin,
        FeedScopedId destination,
        Instant departureInstant,
        int maxRounds,
        double walkSpeedMetersPerSecond
    ) {
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(destination, "destination");
        Objects.requireNonNull(departureInstant, "departureInstant");
        requireStop(origin, "origin");
        requireStop(destination, "destination");

        RaptorSearchResult result = router.route(
            origin,
            destination,
            departureInstant,
            maxRounds,
            walkSpeedMetersPerSecond
        );
        return new RaptorRoutingOutcome(result, reconstructor.reconstruct(result));
    }

    private void requireStop(FeedScopedId stopId, String role) {
        GtfsIndex index = feeds.index(stopId.feedId());
        if (index.stop(stopId).isEmpty()) {
            throw new UnknownTransitStopException(stopId, role);
        }
    }
}
