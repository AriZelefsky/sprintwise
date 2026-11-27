package com.sprintwise.service;

import static com.sprintwise.testing.TestFeed.seconds;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.sprintwise.config.WalkingProperties;
import com.sprintwise.model.GtfsFeed;
import com.sprintwise.raptor.RaptorNetwork;
import com.sprintwise.raptor.RaptorTransferGraph;
import com.sprintwise.raptor.RaptorWalkLeg;
import com.sprintwise.testing.TestFeed;
import com.sprintwise.transfer.StationEntrances;
import com.sprintwise.transfer.Stations;
import com.sprintwise.walking.FixtureFootpathRouter;
import com.sprintwise.walking.GeoPoint;
import com.sprintwise.walking.StationEntrance;
import com.sprintwise.walking.WalkingNetwork;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Phase 4.3: access and egress walks go through a station's best mapped entrance. */
class JourneyPlannerEntranceTest {

    // Station A (parent, platform A1) at 40.0000; station B (standalone) at 40.0100.
    private final GtfsFeed feed = TestFeed.feed("t")
        .station("A", 40.0000, -74.0).stop("A1", 40.0000, -74.0, "A")
        .stop("B", 40.0100, -74.0)
        .trip("AB", "A1", seconds(8, 10), "B", seconds(8, 30))
        .build();
    private final RaptorNetwork network = TestFeed.network(feed);
    private final PlanPlace origin = new PlanPlace.Coordinate(new GeoPoint(39.9970, -74.0), "origin");
    private final PlanPlace destination = new PlanPlace.Coordinate(new GeoPoint(40.0120, -74.0), "dest");

    /**
     * Two entrances at A: the far one routes 400 m, the near one 150 m. B has none.
     * The fixture router matches keys after their namespace ({@code osm-entrance:1} -> {@code 1}).
     */
    private final FixtureFootpathRouter streets = FixtureFootpathRouter.of(Map.of(
        "origin|1", 400.0,
        "origin|2", 150.0,
        "origin|A1", 360.0,
        "B|dest", 230.0
    ));

    @Test
    void accessUsesTheShortestEntranceAndEgressFallsBackToThePlatformPoint() {
        var entrances = StationEntrances.assign(Stations.of(network), List.of(
            new StationEntrance(1, new GeoPoint(40.0004, -74.0), "North Stair"),
            new StationEntrance(2, new GeoPoint(39.9996, -74.0), "South Stair")
        ), 150, 25);
        var legs = plan(entrances);

        RaptorWalkLeg access = assertInstanceOf(RaptorWalkLeg.class, legs.getFirst());
        assertEquals(150.0, access.meters(), 1e-9);
        assertEquals("South Stair", access.footpath().entrance().name());
        assertEquals(217 + 10, access.durationSeconds(),
            "(150 m + 66.5 m station distance) at 1 m/s, plus the 10 s fare gate");

        RaptorWalkLeg egress = assertInstanceOf(RaptorWalkLeg.class, legs.getLast());
        assertEquals(230.0, egress.meters(), 1e-9);
        assertNull(egress.footpath().entrance(), "B has no mapped entrance, so its platform point is used");
        assertEquals(297 + 10, egress.durationSeconds());
    }

    @Test
    void withoutEntrancesWalksUseThePlatformPoint() {
        RaptorWalkLeg access = assertInstanceOf(RaptorWalkLeg.class, plan(StationEntrances.none()).getFirst());
        assertEquals(360.0, access.meters(), 1e-9);
        assertNull(access.footpath().entrance());
    }

    private List<com.sprintwise.raptor.RaptorJourneyLeg> plan(StationEntrances entrances) {
        var settings = new WalkingProperties();
        var planner = new JourneyPlanner(
            TestFeed.catalog(feed),
            network,
            RaptorTransferGraph.none(network.stops().size()),
            WalkingNetwork.available(streets),
            settings,
            entrances
        );
        return planner.plan(new PlanRequest(origin, destination, TestFeed.mondayAt(8, 0, 0), 1.0, 2))
            .itinerary().orElseThrow().legs();
    }
}
