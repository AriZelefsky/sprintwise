package com.sprintwise.transfer;

import static com.sprintwise.testing.TestFeed.seconds;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sprintwise.model.FeedScopedId;
import com.sprintwise.model.TransferRule;
import com.sprintwise.model.TransferType;
import com.sprintwise.raptor.RaptorNetwork;
import com.sprintwise.raptor.RaptorTransfer;
import com.sprintwise.raptor.RaptorTransferGraph;
import com.sprintwise.testing.TestFeed;
import com.sprintwise.walking.FootpathSource;
import com.sprintwise.walking.StraightLineFootpathRouter;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class TransferGraphBuilderTest {

    private static final double REFERENCE_SPEED = 1.33;
    private static final double EPSILON = 1e-9;

    /*
     * mta: stations P (P1, P2) and Q (Q1) 111 m apart; station R (R1, R2) far away.
     * lirr: stops L (333 m from P) and L2 (300 m from L), no parent stations.
     */
    private static final TestFeed MTA = TestFeed.feed("mta")
        .station("P", 40.000, -74.0).stop("P1", 40.000, -74.0, "P").stop("P2", 40.000, -74.0, "P")
        .station("Q", 40.001, -74.0).stop("Q1", 40.001, -74.0, "Q")
        .station("R", 40.020, -74.0).stop("R1", 40.020, -74.0, "R").stop("R2", 40.020, -74.0, "R")
        .trip("PQ", "P1", seconds(8, 0), "Q1", seconds(8, 5))
        .trip("P2R", "P2", seconds(8, 0), "R1", seconds(8, 10))
        .trip("R2X", "R2", seconds(8, 20), "R1", seconds(8, 25))
        .transfer(TransferRule.stops(id("mta", "P"), id("mta", "P"), TransferType.MINIMUM_TIME, 180))
        .transfer(TransferRule.stops(id("mta", "P"), id("mta", "Q"), TransferType.MINIMUM_TIME, 300))
        .transfer(TransferRule.stops(id("mta", "P1"), id("mta", "Q1"), TransferType.NOT_POSSIBLE, null));

    private static final TestFeed LIRR = TestFeed.feed("lirr")
        .stop("L", 40.003, -74.0)
        .stop("L2", 40.0057, -74.0)
        .trip("T1", "L2", seconds(7, 50), "L", seconds(8, 0))
        .trip("T2", "L", seconds(8, 2), "L2", seconds(8, 12))
        .transfer(TransferRule.stops(id("lirr", "L"), id("lirr", "L"), TransferType.MINIMUM_TIME, 300))
        .transfer(new TransferRule(
            id("lirr", "L"), id("lirr", "L"), id("lirr", "T1"), id("lirr", "T2"), TransferType.TIMED, null
        ));

    private final RaptorNetwork network = TestFeed.network(MTA.build(), LIRR.build());
    private final StraightLineFootpathRouter streets = new StraightLineFootpathRouter(1.25);
    private final RaptorTransferGraph graph = new TransferGraphBuilder(REFERENCE_SPEED, 120, 500, 800)
        .build(network, Optional.of(streets));

    @Test
    void parentStationSelfRuleBecomesAPlatformChangeButNotSamePlatformSlack() {
        RaptorTransfer change = edge("mta:P1", "mta:P2").orElseThrow();
        assertEquals(180 * REFERENCE_SPEED, change.meters(), EPSILON);
        assertEquals(FootpathSource.GTFS_TRANSFER, change.footpath().source());
        assertEquals(0, graph.sameStopReboardMeters(index("mta:P1")), EPSILON);
    }

    @Test
    void exactStopRuleOverridesParentRuleAndForbiddenTransfersStayForbidden() {
        assertTrue(edge("mta:P1", "mta:Q1").isEmpty(), "type 3 between exact stops must forbid");
        RaptorTransfer allowed = edge("mta:P2", "mta:Q1").orElseThrow();
        assertEquals(300 * REFERENCE_SPEED, allowed.meters(), EPSILON);
        assertEquals(FootpathSource.GTFS_TRANSFER, allowed.footpath().source());
    }

    @Test
    void exactStopSelfRuleSetsReboardSlackAndTimedTripsWaiveIt() {
        int stopL = index("lirr:L");
        assertEquals(300 * REFERENCE_SPEED, graph.sameStopReboardMeters(stopL), EPSILON);
        int t1 = network.tripIndex(id("lirr", "T1")).orElseThrow();
        int t2 = network.tripIndex(id("lirr", "T2")).orElseThrow();
        assertArrayEquals(new int[] {t2}, graph.timedTransferTargets(stopL, t1));
        assertEquals(0, graph.timedTransferTargets(stopL, t2).length);
    }

    @Test
    void aDefaultReboardSlackAppliesEverywhereExceptWhereGtfsNamesTheStop() {
        RaptorTransferGraph withDefault = new TransferGraphBuilder(REFERENCE_SPEED, 120, 60, 500, 800)
            .build(network, Optional.of(streets));
        assertEquals(60 * REFERENCE_SPEED, withDefault.sameStopReboardMeters(index("mta:P1")), EPSILON);
        assertEquals(60 * REFERENCE_SPEED, withDefault.sameStopReboardMeters(index("lirr:L2")), EPSILON);
        assertEquals(300 * REFERENCE_SPEED, withDefault.sameStopReboardMeters(index("lirr:L")), EPSILON);
        assertEquals(0, withDefault.sameStopReboardMeters(index("mta:P")), EPSILON, "stations are not boarded");
    }

    @Test
    void streetTransfersBetweenStationsCarryTwoStationAllowancesAndTheFloorReachesTheGraph() {
        RaptorTransferGraph provisional = new TransferGraphBuilder(new TransferGraphBuilder.Settings(
            REFERENCE_SPEED, 120, 60, 66.5, 10, 30, 500, 800
        )).build(network, Optional.of(streets));
        RaptorTransfer street = provisional.transfersFrom(index("mta:P1")).stream()
            .filter(edge -> edge.toStopIndex() == index("lirr:L"))
            .findFirst()
            .orElseThrow();
        assertEquals(20, street.footpath().fixedSeconds(), "exit one station, enter another: two fare gates");
        assertEquals(133.0, street.footpath().stationMeters(), 1e-9, "and two station-access distances");
        RaptorTransfer inStation = provisional.transfersFrom(index("mta:R1")).stream()
            .filter(edge -> edge.toStopIndex() == index("mta:R2"))
            .findFirst()
            .orElseThrow();
        assertEquals(0, inStation.footpath().fixedSeconds(), "platform changes stay inside the station");
        assertEquals(0, inStation.footpath().stationMeters(), 1e-9);
        assertEquals(30, provisional.minimumTransferSeconds());
        assertEquals(0, graph.minimumTransferSeconds());
    }

    @Test
    void platformsWithoutARuleGetTheDefaultInStationChange() {
        RaptorTransfer change = edge("mta:R1", "mta:R2").orElseThrow();
        assertEquals(FootpathSource.IN_STATION_DEFAULT, change.footpath().source());
        assertEquals(120 * REFERENCE_SPEED, change.meters(), EPSILON);
    }

    @Test
    void nearbyStationsWithoutRulesAreStreetRoutedAcrossFeedsInBothDirections() {
        RaptorTransfer toLirr = edge("mta:P1", "lirr:L").orElseThrow();
        RaptorTransfer back = edge("lirr:L", "mta:P2").orElseThrow();
        assertEquals(FootpathSource.FIXTURE, toLirr.footpath().source());
        assertEquals(333.6 * 1.25, toLirr.meters(), 1.0);
        assertEquals(toLirr.meters(), back.meters(), EPSILON);
        assertTrue(edge("lirr:L", "lirr:L2").isPresent(), "300 m apart is within the limit");
        assertTrue(edge("mta:Q1", "lirr:L2").isEmpty(), "522 m apart exceeds the straight-line limit");
        assertTrue(edge("mta:P1", "mta:R1").isEmpty(), "far stations are not connected");
    }

    @Test
    void withoutStreetRoutingOnlyGtfsAndInStationTransfersRemain() {
        RaptorTransferGraph gtfsOnly = new TransferGraphBuilder(REFERENCE_SPEED, 120, 500, 800)
            .build(network, Optional.empty());
        assertTrue(gtfsOnly.transfersFrom(index("mta:P1")).stream()
            .noneMatch(edge -> edge.footpath().source() == FootpathSource.FIXTURE));
        assertEquals(
            graph.transferCountsBySource().get(FootpathSource.GTFS_TRANSFER),
            gtfsOnly.transferCountsBySource().get(FootpathSource.GTFS_TRANSFER)
        );
    }

    private Optional<RaptorTransfer> edge(String from, String to) {
        int target = index(to);
        return graph.transfersFrom(index(from)).stream()
            .filter(edge -> edge.toStopIndex() == target)
            .findFirst();
    }

    private int index(String scoped) {
        String[] parts = scoped.split(":");
        return network.stopIndex(id(parts[0], parts[1])).orElseThrow();
    }

    private static FeedScopedId id(String feedId, String rawId) {
        return new FeedScopedId(feedId, rawId);
    }
}
