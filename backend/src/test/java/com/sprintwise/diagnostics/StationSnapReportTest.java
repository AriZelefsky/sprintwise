package com.sprintwise.diagnostics;

import static com.sprintwise.testing.TestFeed.seconds;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sprintwise.raptor.RaptorNetwork;
import com.sprintwise.testing.TestFeed;
import com.sprintwise.walking.PointSnapper;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class StationSnapReportTest {

    /*
     * mta: parent P with two served platforms; standalone S served; parent U whose only
     * child has no trips (not served). lirr: standalone L served (far off the graph) and
     * X served (unsnappable).
     */
    private final RaptorNetwork network = TestFeed.network(
        TestFeed.feed("mta")
            .station("P", 40.100, -74.0).stop("P1", 40.100, -74.0, "P").stop("P2", 40.100, -74.0, "P")
            .stop("S", 40.200, -74.0)
            .station("U", 40.300, -74.0).stop("U1", 40.300, -74.0, "U")
            .trip("PS", "P1", seconds(8, 0), "S", seconds(8, 5))
            .trip("SP", "S", seconds(9, 0), "P2", seconds(9, 5))
            .build(),
        TestFeed.feed("lirr")
            .stop("L", 40.400, -73.0)
            .stop("X", 40.500, -73.0)
            .trip("LX", "L", seconds(8, 0), "X", seconds(8, 30))
            .build()
    );

    /** Snap distance keyed by latitude, so each station gets a known value. */
    private static final PointSnapper SNAPPER = point -> Map.of(
        40.1, 12.0,
        40.2, 55.0,
        40.3, 999.0,
        40.4, 180.0
    ).getOrDefault(Math.round(point.latitude() * 10) / 10.0, Double.POSITIVE_INFINITY);

    @Test
    void measuresEachServedStationOnceWorstFirst() {
        StationSnapReport report = StationSnapReport.measure(network, SNAPPER, 50);

        assertTrue(report.isAvailable());
        assertEquals(List.of("lirr:X", "lirr:L", "mta:S", "mta:P"), ids(report.entries()),
            "unserved U is skipped and P's two platforms are one station");
        assertEquals(2, report.entries().getLast().servedStopCount());
        assertEquals(List.of("lirr:X", "lirr:L", "mta:S"), ids(report.flagged()));
        assertEquals(1, report.unsnappableCount());
        assertTrue(report.entries().getFirst().unsnappable());
        assertEquals(55.0, report.percentileMeters(50), 1e-9);
        assertEquals(180.0, report.percentileMeters(95), 1e-9);
    }

    @Test
    void theThresholdDecidesWhatIsFlagged() {
        assertEquals(List.of("lirr:X"), ids(StationSnapReport.measure(network, SNAPPER, 500).flagged()));
        assertEquals(4, StationSnapReport.measure(network, SNAPPER, 0).flagged().size());
        assertThrows(IllegalArgumentException.class, () -> StationSnapReport.measure(network, SNAPPER, -1));
    }

    @Test
    void anUnavailableReportSaysWhy() {
        StationSnapReport report = StationSnapReport.unavailable("walking disabled").log();
        assertFalse(report.isAvailable());
        assertEquals("walking disabled", report.unavailableReason().orElseThrow());
        assertTrue(report.entries().isEmpty());
    }

    private static List<String> ids(List<StationSnapReport.Entry> entries) {
        return entries.stream().map(entry -> entry.stationId().toString()).toList();
    }
}
