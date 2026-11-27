package com.sprintwise.transfer;

import static com.sprintwise.testing.TestFeed.seconds;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sprintwise.model.FeedScopedId;
import com.sprintwise.raptor.RaptorNetwork;
import com.sprintwise.raptor.RaptorTransfer;
import com.sprintwise.raptor.RaptorTransferGraph;
import com.sprintwise.testing.TestFeed;
import com.sprintwise.walking.GeoPoint;
import com.sprintwise.walking.StationEntrance;
import com.sprintwise.walking.StraightLineFootpathRouter;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class StationEntrancesTest {

    /*
     * Stations A (parent with platforms A1, A2) at 40.0000 and B (standalone) at 40.0030,
     * 334 m apart; C (standalone) at 40.0000/-73.9990, 85 m east of A.
     */
    private final RaptorNetwork network = TestFeed.network(TestFeed.feed("t")
        .station("A", 40.0000, -74.0000).stop("A1", 40.0000, -74.0000, "A").stop("A2", 40.0000, -74.0000, "A")
        .stop("B", 40.0030, -74.0000)
        .stop("C", 40.0000, -73.9990)
        .trip("AB", "A1", seconds(8, 0), "B", seconds(8, 5))
        .trip("BC", "B", seconds(9, 0), "C", seconds(9, 5))
        .trip("CA", "C", seconds(10, 0), "A2", seconds(10, 5))
        .build());
    private final Stations stations = Stations.of(network);

    private static StationEntrance entrance(long id, double lat, double lon) {
        return new StationEntrance(id, new GeoPoint(lat, lon), null);
    }

    @Test
    void anEntranceGoesToItsNearestStationAndToStationsWithinTheTieMargin() {
        var entrances = StationEntrances.assign(stations, List.of(
            entrance(1, 40.0002, -74.0000),   // 22 m from A
            entrance(2, 40.0028, -74.0000),   // 22 m from B
            entrance(3, 40.0000, -73.9995),   // 42 m from A and 42 m from C: shared
            entrance(4, 40.0100, -74.0000)    // 780 m from B: unmatched
        ), 150, 25);

        assertEquals(List.of(1L, 3L), ids(entrances, "A"));
        assertEquals(List.of(2L), ids(entrances, "B"));
        assertEquals(List.of(3L), ids(entrances, "C"));
        assertTrue(entrances.hasEntrances(index("A")));
        assertEquals(List.of(3L, 1L),
            entrances.nearestTo(index("A"), new GeoPoint(40.0000, -73.9990), 2).stream()
                .map(StationEntrance::osmNodeId).toList(), "nearest to the requested point first");
    }

    @Test
    void theProductionDefaultGivesEachEntranceOnlyToItsNearestStation() {
        var entrances = StationEntrances.assign(stations, List.of(
            entrance(3, 40.0000, -73.9995)    // 42 m from A and 42 m from C
        ), 150, new com.sprintwise.config.WalkingProperties().getEntranceTieMarginMeters());
        int holders = (entrances.hasEntrances(index("A")) ? 1 : 0) + (entrances.hasEntrances(index("C")) ? 1 : 0);
        assertEquals(1, holders, "a midway entrance must not be shared by two separate stations");
    }

    @Test
    void aSharedEntranceNeverBecomesAZeroLengthStreetTransfer() {
        var shared = StationEntrances.assign(stations, List.of(
            entrance(3, 40.0000, -73.9995)
        ), 150, 25);
        RaptorTransferGraph graph = new TransferGraphBuilder(1.33, 120, 500, 800)
            .build(stations, Optional.of(new StraightLineFootpathRouter(1.0)), shared);
        assertTrue(edge(graph, "A1", "C").meters() > 0, "routed from the other station's point, not door to same door");
    }

    @Test
    void streetTransfersRouteBetweenTheEntrancesFacingEachOther() {
        var entrances = StationEntrances.assign(stations, List.of(
            entrance(1, 40.0010, -74.0000),   // A's entrance toward B
            entrance(2, 40.0020, -74.0000)    // B's entrance toward A
        ), 150, 25);
        var router = new StraightLineFootpathRouter(1.0);
        RaptorTransferGraph withDoors = new TransferGraphBuilder(1.33, 120, 500, 800)
            .build(stations, Optional.of(router), entrances);
        RaptorTransferGraph withoutDoors = new TransferGraphBuilder(1.33, 120, 500, 800)
            .build(network, Optional.of(router));

        double doorToDoor = edge(withDoors, "A1", "B").meters();
        double centreToCentre = edge(withoutDoors, "A1", "B").meters();
        assertEquals(111.2, doorToDoor, 1.0);
        assertEquals(333.6, centreToCentre, 1.0);
    }

    private RaptorTransfer edge(RaptorTransferGraph graph, String from, String to) {
        int target = index(to);
        return graph.transfersFrom(index(from)).stream()
            .filter(transfer -> transfer.toStopIndex() == target)
            .findFirst()
            .orElseThrow();
    }

    private List<Long> ids(StationEntrances entrances, String station) {
        return entrances.of(index(station)).stream().map(StationEntrance::osmNodeId).toList();
    }

    private int index(String rawId) {
        return network.stopIndex(new FeedScopedId("t", rawId)).orElseThrow();
    }
}
