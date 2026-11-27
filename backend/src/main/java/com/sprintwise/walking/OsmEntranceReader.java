package com.sprintwise.walking;

import com.graphhopper.reader.ReaderElement;
import com.graphhopper.reader.ReaderNode;
import com.graphhopper.reader.osm.OSMInputFile;
import com.graphhopper.reader.osm.SkipOptions;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Reads station entrances from the frozen OSM extract (ROUTING-PLAN Phase 4.3).
 *
 * <p>Only nodes are scanned. The result is cached in a small CSV whose header
 * records the source file's absolute path, size, and modification time; a
 * mismatch rebuilds it. The cache is derived data, like the GraphHopper graph.</p>
 */
public final class OsmEntranceReader {

    private static final Logger LOG = LoggerFactory.getLogger(OsmEntranceReader.class);
    private static final String HEADER_PREFIX = "# source=";

    private OsmEntranceReader() {}

    public static List<StationEntrance> read(Path osmFile, Path cacheFile) {
        Objects.requireNonNull(osmFile, "osmFile");
        Objects.requireNonNull(cacheFile, "cacheFile");
        Path osm = osmFile.toAbsolutePath().normalize();
        try {
            String header = header(osm);
            if (Files.isRegularFile(cacheFile)) {
                List<String> lines = Files.readAllLines(cacheFile, StandardCharsets.UTF_8);
                if (!lines.isEmpty() && lines.getFirst().equals(header)) {
                    List<StationEntrance> cached = parse(lines.subList(1, lines.size()));
                    LOG.info("Loaded {} station entrances from {}", cached.size(), cacheFile);
                    return cached;
                }
            }
            Instant started = Instant.now();
            List<StationEntrance> entrances = scan(osm);
            write(cacheFile, header, entrances);
            LOG.info(
                "Read {} station entrances from {} in {} s; cached in {}",
                entrances.size(),
                osm,
                Duration.between(started, Instant.now()).toSeconds(),
                cacheFile
            );
            return entrances;
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    /** Whether an OSM node marks a station entrance. */
    static boolean isEntrance(ReaderElement node) {
        return node.hasTag("railway", "subway_entrance", "train_station_entrance")
            || node.hasTag("public_transport", "entrance");
    }

    private static List<StationEntrance> scan(Path osm) throws IOException {
        var entrances = new ArrayList<StationEntrance>();
        try (var input = new OSMInputFile(osm.toFile())
            .setWorkerThreads(Math.max(1, Runtime.getRuntime().availableProcessors() / 2))
            .setSkipOptions(new SkipOptions(false, true, true))
            .open()) {
            ReaderElement element;
            while ((element = input.getNext()) != null) {
                if (element instanceof ReaderNode node && isEntrance(node)) {
                    entrances.add(new StationEntrance(
                        node.getId(),
                        new GeoPoint(node.getLat(), node.getLon()),
                        node.getTag("name")
                    ));
                }
            }
        } catch (javax.xml.stream.XMLStreamException exception) {
            throw new IOException("Cannot read OSM file " + osm, exception);
        }
        entrances.sort(Comparator.comparingLong(StationEntrance::osmNodeId));
        return List.copyOf(entrances);
    }

    private static String header(Path osm) throws IOException {
        return HEADER_PREFIX + osm + " size=" + Files.size(osm)
            + " modified=" + Files.getLastModifiedTime(osm).toMillis();
    }

    private static void write(Path cacheFile, String header, List<StationEntrance> entrances) throws IOException {
        var lines = new ArrayList<String>(entrances.size() + 2);
        lines.add(header);
        lines.add("osm_node_id,lat,lon,name");
        for (StationEntrance entrance : entrances) {
            // The name is the last column and parsing splits into at most 4 fields, so commas are safe.
            String name = entrance.name() == null ? "" : entrance.name().replace('\n', ' ').replace('\r', ' ');
            lines.add(entrance.osmNodeId() + "," + entrance.point().latitude() + ","
                + entrance.point().longitude() + "," + name);
        }
        Path parent = cacheFile.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path temporary = cacheFile.resolveSibling(cacheFile.getFileName() + ".tmp");
        Files.write(temporary, lines, StandardCharsets.UTF_8);
        Files.move(temporary, cacheFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    private static List<StationEntrance> parse(List<String> lines) {
        var entrances = new ArrayList<StationEntrance>();
        for (String line : lines.subList(1, lines.size())) {
            if (line.isBlank()) {
                continue;
            }
            String[] fields = line.split(",", 4);
            entrances.add(new StationEntrance(
                Long.parseLong(fields[0]),
                new GeoPoint(Double.parseDouble(fields[1]), Double.parseDouble(fields[2])),
                fields.length > 3 ? fields[3] : null
            ));
        }
        return List.copyOf(entrances);
    }
}
