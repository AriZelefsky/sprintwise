package com.sprintwise.walking;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OsmEntranceReaderTest {

    @Test
    void readsOnlyEntranceNodesAndCachesThem(@TempDir Path directory) throws Exception {
        Path osm = directory.resolve("entrances.osm");
        Files.copy(fixture(), osm);
        Path cache = directory.resolve("cache/station-entrances.csv");

        List<StationEntrance> read = OsmEntranceReader.read(osm, cache);

        assertEquals(List.of(11L, 12L, 13L), read.stream().map(StationEntrance::osmNodeId).toList());
        assertEquals("North Stair", read.get(0).name());
        assertEquals(null, read.get(1).name());
        assertEquals(40.0019, read.get(1).point().latitude(), 1e-9);
        assertTrue(Files.isRegularFile(cache));

        // A second read with the same OSM file comes from the cache and leaves it unchanged.
        String cached = Files.readString(cache);
        assertEquals(read, OsmEntranceReader.read(osm, cache));
        assertEquals(cached, Files.readString(cache));
        assertEquals("Plaza, east side", OsmEntranceReader.read(osm, cache).get(2).name(),
            "a comma in a name survives the cache round trip");
    }

    @Test
    void aChangedOsmFileRebuildsTheCache(@TempDir Path directory) throws Exception {
        Path osm = directory.resolve("entrances.osm");
        Files.copy(fixture(), osm);
        Path cache = directory.resolve("station-entrances.csv");
        OsmEntranceReader.read(osm, cache);

        Files.writeString(osm, Files.readString(osm).replace("<node id=\"12\"", "<node id=\"99\""));
        Files.setLastModifiedTime(osm, FileTime.fromMillis(Files.getLastModifiedTime(osm).toMillis() + 5_000));

        assertEquals(
            List.of(11L, 13L, 99L),
            OsmEntranceReader.read(osm, cache).stream().map(StationEntrance::osmNodeId).toList()
        );
    }

    private static Path fixture() throws Exception {
        return Path.of(OsmEntranceReaderTest.class.getClassLoader().getResource("fixtures/osm/entrances.osm").toURI());
    }
}
