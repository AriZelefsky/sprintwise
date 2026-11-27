package com.sprintwise.transfer;

import static com.sprintwise.testing.TestFeed.seconds;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sprintwise.model.FeedScopedId;
import com.sprintwise.raptor.RaptorNetwork;
import com.sprintwise.testing.TestFeed;
import com.sprintwise.walking.Footpath;
import com.sprintwise.walking.FootpathSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StationAccessTest {

    private static final double REFERENCE = 1.33;

    // mta: 101 (elevated in the dataset), 142 (South Ferry: dataset says Subway, override says deep),
    // 201 (open cut). lirr: 102 (Jamaica override, elevated), 217 (Woodmere, LIRR default).
    // toy: X (no type source at all).
    private final RaptorNetwork network = TestFeed.network(
        TestFeed.feed("mta")
            .station("101", 40.00, -74.0).stop("101N", 40.00, -74.0, "101")
            .station("142", 40.01, -74.0).stop("142N", 40.01, -74.0, "142")
            .station("201", 40.02, -74.0).stop("201N", 40.02, -74.0, "201")
            .trip("M", "101N", seconds(8, 0), "142N", seconds(8, 5), "201N", seconds(8, 9))
            .build(),
        TestFeed.feed("lirr")
            .stop("102", 40.10, -73.8).stop("217", 40.20, -73.7)
            .trip("L", "102", seconds(8, 0), "217", seconds(8, 30))
            .build(),
        TestFeed.feed("toy")
            .stop("X", 41.0, -73.0).stop("Y", 41.1, -73.0)
            .trip("T", "X", seconds(8, 0), "Y", seconds(8, 9))
            .build()
    );
    private final Stations stations = Stations.of(network);

    @Test
    void typesComeFromTheMtaDatasetLirrDefaultAndOverridesInThatOrder(@TempDir Path directory) throws Exception {
        Path csv = directory.resolve("mta.csv");
        Files.writeString(csv, String.join("\n",
            "GTFS Stop ID,Station ID,Stop Name,Daytime Routes,Structure,Georeference",
            "101,1,Van Cortlandt Park,1,Elevated,POINT (-73.89 40.88)",
            "142,2,\"South Ferry, Whitehall\",1,Subway,POINT (-74.01 40.70)",
            "201,3,Open Cut Place,2,Open Cut,POINT (-73.9 40.8)",
            ""));
        StationAccess access = StationAccess.load(stations, Optional.of(csv), REFERENCE, 66.5, 10);

        assertEquals(StationType.SUBWAY_ELEVATED, access.type(index("mta", "101")).orElseThrow());
        assertEquals(StationType.SUBWAY_DEEP, access.type(index("mta", "142")).orElseThrow(),
            "the hand-checked override beats the dataset's 'Subway'");
        assertEquals(StationType.SUBWAY_AT_GRADE, access.type(index("mta", "201")).orElseThrow());
        assertEquals(StationType.LIRR_ELEVATED, access.type(index("lirr", "102")).orElseThrow());
        assertEquals(StationType.LIRR_OPEN_AIR, access.type(index("lirr", "217")).orElseThrow());
        assertTrue(access.type(index("toy", "X")).isEmpty());

        assertEquals(35 * REFERENCE, access.meters(index("mta", "101")), 1e-9);
        assertEquals(10, access.fixedSeconds(index("mta", "101")));
        assertEquals(15 * REFERENCE, access.meters(index("lirr", "217")), 1e-9);
        assertEquals(0, access.fixedSeconds(index("lirr", "217")), "no fare gates on the LIRR");
        assertEquals(66.5, access.meters(index("toy", "X")), 1e-9, "untyped stations use the default");
        assertEquals(10, access.fixedSeconds(index("toy", "X")));
    }

    @Test
    void oneEndForAccessAndBothEndsForStreetTransfers() {
        StationAccess access = StationAccess.load(stations, Optional.empty(), REFERENCE, 66.5, 10);
        Footpath street = Footpath.synthetic(100, FootpathSource.FIXTURE);

        Footpath egress = access.oneEnd(street, index("lirr", "217"));
        assertEquals(100, egress.meters(), 1e-9, "street distance unchanged");
        assertEquals(15 * REFERENCE, egress.stationMeters(), 1e-9);

        Footpath transfer = access.bothEnds(street, index("mta", "142"), index("lirr", "102"));
        assertEquals((120 + 45) * REFERENCE, transfer.stationMeters(), 1e-9, "deep subway exit + elevated LIRR entry");
        assertEquals(10, transfer.fixedSeconds(), "one subway fare gate, none on the LIRR");
    }

    @Test
    void everyOverrideNamesAKnownType() {
        List<StationAccess.TypeOverride> overrides = StationAccess.readOverrides();
        assertTrue(overrides.size() >= 14);
        assertTrue(overrides.stream().allMatch(o -> !o.reason().isBlank()), "every override needs a reason");
        assertThrows(IllegalArgumentException.class, () -> StationType.fromMtaStructure("Floating"));
    }

    private int index(String feed, String id) {
        return network.stopIndex(new FeedScopedId(feed, id)).orElseThrow();
    }
}
