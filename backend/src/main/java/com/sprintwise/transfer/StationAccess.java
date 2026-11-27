package com.sprintwise.transfer;

import com.sprintwise.model.FeedScopedId;
import com.sprintwise.walking.Footpath;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Entry/exit time per station end, by station type (ROUTING-PLAN Phase 4.4,
 * docs/STATION-ACCESS-ASSUMPTIONS.md).
 *
 * <ul>
 *   <li>MTA subway stations: the MTA open-data "Subway Stations" {@code Structure}
 *   field, joined on the GTFS parent stop ID (frozen copy in
 *   {@code data/mta-stations/}).</li>
 *   <li>LIRR stations: open-air by default.</li>
 *   <li>Both: overridden by the hand-checked {@code station-type-overrides.csv}
 *   (deep, elevator-dependent, terminals, elevated LIRR).</li>
 *   <li>Any other station: the configured default distance and fixed time.</li>
 * </ul>
 */
public final class StationAccess {

    private static final Logger LOG = LoggerFactory.getLogger(StationAccess.class);
    public static final String OVERRIDES_RESOURCE = "station-type-overrides.csv";

    private final Map<Integer, StationType> types;
    private final double referenceSpeedMetersPerSecond;
    private final double defaultMeters;
    private final int defaultFixedSeconds;

    private StationAccess(
        Map<Integer, StationType> types,
        double referenceSpeedMetersPerSecond,
        double defaultMeters,
        int defaultFixedSeconds
    ) {
        this.types = Map.copyOf(types);
        this.referenceSpeedMetersPerSecond = referenceSpeedMetersPerSecond;
        this.defaultMeters = defaultMeters;
        this.defaultFixedSeconds = defaultFixedSeconds;
    }

    /** Every station gets the configured default (no station types). */
    public static StationAccess uniform(double defaultMeters, int defaultFixedSeconds) {
        return new StationAccess(Map.of(), 1.33, defaultMeters, defaultFixedSeconds);
    }

    /**
     * @param mtaStations the MTA "Subway Stations" CSV, or empty to use the default for subway stations
     */
    public static StationAccess load(
        Stations stations,
        Optional<Path> mtaStations,
        double referenceSpeedMetersPerSecond,
        double defaultMeters,
        int defaultFixedSeconds
    ) {
        Objects.requireNonNull(stations, "stations");
        var types = new HashMap<Integer, StationType>();
        var sources = new EnumMap<Source, Integer>(Source.class);
        for (int station : stations.platformsByStation().keySet()) {
            if ("lirr".equals(stations.network().stop(station).id().feedId())) {
                types.put(station, StationType.LIRR_OPEN_AIR);
                sources.merge(Source.LIRR_DEFAULT, 1, Integer::sum);
            }
        }
        mtaStations.ifPresent(path -> readMtaStructures(path).forEach((stopId, type) ->
            stationIndex(stations, new FeedScopedId("mta", stopId)).ifPresent(station -> {
                types.put(station, type);
                sources.merge(Source.MTA_DATASET, 1, Integer::sum);
            })
        ));
        for (TypeOverride override : readOverrides()) {
            stationIndex(stations, override.stationId()).ifPresentOrElse(
                station -> {
                    types.put(station, override.type());
                    sources.merge(Source.OVERRIDE, 1, Integer::sum);
                },
                () -> LOG.warn("Station type override for unknown station {}", override.stationId())
            );
        }
        long untyped = stations.platformsByStation().keySet().stream().filter(s -> !types.containsKey(s)).count();
        LOG.info(
            "Station types: {} (MTA dataset {}, LIRR default {}, overrides {}); {} stations use the default {} m + {} s",
            countByType(types),
            sources.getOrDefault(Source.MTA_DATASET, 0),
            sources.getOrDefault(Source.LIRR_DEFAULT, 0),
            sources.getOrDefault(Source.OVERRIDE, 0),
            untyped,
            defaultMeters,
            defaultFixedSeconds
        );
        return new StationAccess(types, referenceSpeedMetersPerSecond, defaultMeters, defaultFixedSeconds);
    }

    public Optional<StationType> type(int stationIndex) {
        return Optional.ofNullable(types.get(stationIndex));
    }

    /** Equivalent walking meters for one end at this station (scales with speed, sprintable). */
    public double meters(int stationIndex) {
        StationType type = types.get(stationIndex);
        return type == null ? defaultMeters : type.distanceSeconds() * referenceSpeedMetersPerSecond;
    }

    /** Fixed seconds for one end at this station (fare gate, elevators). */
    public int fixedSeconds(int stationIndex) {
        StationType type = types.get(stationIndex);
        return type == null ? defaultFixedSeconds : type.fixedSeconds();
    }

    /** An access or egress walk: one station end. */
    public Footpath oneEnd(Footpath footpath, int stationIndex) {
        return footpath.withStationAccess(meters(stationIndex), fixedSeconds(stationIndex));
    }

    /** A street transfer: leave station {@code from}, enter station {@code to}. */
    public Footpath bothEnds(Footpath footpath, int from, int to) {
        return footpath.withStationAccess(meters(from) + meters(to), fixedSeconds(from) + fixedSeconds(to));
    }

    private static OptionalInt stationIndex(Stations stations, FeedScopedId id) {
        OptionalInt index = stations.network().stopIndex(id);
        if (index.isEmpty() || !stations.platformsByStation().containsKey(index.getAsInt())) {
            return OptionalInt.empty();
        }
        return index;
    }

    /** GTFS parent stop ID -> type, from the MTA open-data CSV. */
    static Map<String, StationType> readMtaStructures(Path csv) {
        try {
            List<String> lines = Files.readAllLines(csv, StandardCharsets.UTF_8);
            List<String> header = splitCsv(lines.getFirst());
            int idColumn = header.indexOf("GTFS Stop ID");
            int structureColumn = header.indexOf("Structure");
            if (idColumn < 0 || structureColumn < 0) {
                throw new IllegalArgumentException(csv + " lacks 'GTFS Stop ID' or 'Structure' columns");
            }
            var result = new HashMap<String, StationType>();
            for (String line : lines.subList(1, lines.size())) {
                if (line.isBlank()) {
                    continue;
                }
                List<String> fields = splitCsv(line);
                result.put(fields.get(idColumn).strip(), StationType.fromMtaStructure(fields.get(structureColumn)));
            }
            return result;
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    static List<TypeOverride> readOverrides() {
        InputStream stream = StationAccess.class.getClassLoader().getResourceAsStream(OVERRIDES_RESOURCE);
        if (stream == null) {
            throw new IllegalStateException("Missing classpath resource " + OVERRIDES_RESOURCE);
        }
        var overrides = new ArrayList<TypeOverride>();
        try (var reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank() || line.startsWith("#")) {
                    continue;
                }
                String[] fields = line.split(",", 4);
                overrides.add(new TypeOverride(
                    new FeedScopedId(fields[0].strip(), fields[1].strip()),
                    StationType.valueOf(fields[2].strip()),
                    fields.length > 3 ? fields[3].strip() : ""
                ));
            }
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
        return List.copyOf(overrides);
    }

    /** Minimal RFC 4180 split: commas inside double quotes do not separate fields. */
    static List<String> splitCsv(String line) {
        var fields = new ArrayList<String>();
        var current = new StringBuilder();
        boolean quoted = false;
        for (int index = 0; index < line.length(); index++) {
            char c = line.charAt(index);
            if (c == '"') {
                if (quoted && index + 1 < line.length() && line.charAt(index + 1) == '"') {
                    current.append('"');
                    index++;
                } else {
                    quoted = !quoted;
                }
            } else if (c == ',' && !quoted) {
                fields.add(current.toString());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        fields.add(current.toString());
        return fields;
    }

    private static Map<StationType, Long> countByType(Map<Integer, StationType> types) {
        var counts = new EnumMap<StationType, Long>(StationType.class);
        types.values().forEach(type -> counts.merge(type, 1L, Long::sum));
        return counts;
    }

    record TypeOverride(FeedScopedId stationId, StationType type, String reason) {}

    private enum Source { MTA_DATASET, LIRR_DEFAULT, OVERRIDE }
}
