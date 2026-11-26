package com.sprintwise.walking;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Test replacement for GraphHopper backed by {@code mock-graphhopper-footpaths.csv}.
 *
 * <p>Endpoints are matched by key: a feed-scoped stop key such as {@code syn:A}
 * matches the CSV id {@code A}; request labels such as {@code START} match as-is.
 * Paths are symmetric. Unknown pairs have no path.</p>
 */
public final class FixtureFootpathRouter implements FootpathRouter {

    private final Map<String, Double> metersByPair;

    private FixtureFootpathRouter(Map<String, Double> metersByPair) {
        this.metersByPair = Map.copyOf(metersByPair);
    }

    public static FixtureFootpathRouter fromCsv(Path csv) {
        try {
            List<String> lines = Files.readAllLines(csv);
            var meters = new HashMap<String, Double>();
            for (String line : lines.subList(1, lines.size())) {
                if (line.isBlank()) {
                    continue;
                }
                String[] fields = line.split(",");
                meters.put(fields[0] + "|" + fields[1], Double.parseDouble(fields[2]));
            }
            return new FixtureFootpathRouter(meters);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    public static FixtureFootpathRouter of(Map<String, Double> metersByPair) {
        return new FixtureFootpathRouter(metersByPair);
    }

    @Override
    public Optional<Footpath> route(WalkEndpoint from, WalkEndpoint to) {
        String a = rawKey(from.key());
        String b = rawKey(to.key());
        Double meters = metersByPair.get(a + "|" + b);
        if (meters == null) {
            meters = metersByPair.get(b + "|" + a);
        }
        return meters == null
            ? Optional.empty()
            : Optional.of(new Footpath(meters, FootpathSource.FIXTURE, List.of(from.point(), to.point()), 0, 0));
    }

    private static String rawKey(String key) {
        int separator = key.indexOf(':');
        return separator < 0 ? key : key.substring(separator + 1);
    }
}
