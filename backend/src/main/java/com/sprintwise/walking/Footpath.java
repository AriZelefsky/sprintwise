package com.sprintwise.walking;

import java.util.List;
import java.util.Objects;

/**
 * A speed-independent pedestrian path. SprintWise times it as
 * {@code (meters + stationMeters) / speed + fixedSeconds}. Nothing here depends
 * on speed, so one cached path serves every user.
 *
 * <p>Station entry/exit (stairs, passages, escalators, fare control, elevators)
 * is split in two (docs/STATION-ACCESS-ASSUMPTIONS.md):</p>
 * <ul>
 *   <li>{@code stationMeters}: the part that scales with how fast you move, as an
 *   equivalent walking distance. It is kept apart from {@code meters} so displayed
 *   street distances stay real. Phase 6 sprinting may shorten it.</li>
 *   <li>{@code fixedSeconds}: the part no amount of hurrying shortens (fare gate,
 *   elevator wait and ride).</li>
 * </ul>
 *
 * <p>{@code entrance} is the station entrance an access or egress walk uses, when
 * the station has mapped entrances (Phase 4.3); it is display information only.</p>
 *
 * <p>Snap distances are how far each endpoint was from the street graph. They are
 * reported for diagnostics and are not added to {@link #meters()}: GraphHopper
 * owns the path length.</p>
 */
public record Footpath(
    double meters,
    FootpathSource source,
    List<GeoPoint> geometry,
    double fromSnapMeters,
    double toSnapMeters,
    double stationMeters,
    int fixedSeconds,
    StationEntrance entrance
) {

    public Footpath {
        if (!Double.isFinite(meters) || meters < 0) {
            throw new IllegalArgumentException("Footpath meters must be finite and non-negative");
        }
        Objects.requireNonNull(source, "source");
        geometry = List.copyOf(geometry);
        if (fromSnapMeters < 0 || toSnapMeters < 0) {
            throw new IllegalArgumentException("Snap distances must not be negative");
        }
        if (!Double.isFinite(stationMeters) || stationMeters < 0) {
            throw new IllegalArgumentException("Station equivalent meters must be finite and non-negative");
        }
        if (fixedSeconds < 0) {
            throw new IllegalArgumentException("Fixed footpath seconds must not be negative");
        }
    }

    /** A path with no station-access distance. */
    public Footpath(
        double meters,
        FootpathSource source,
        List<GeoPoint> geometry,
        double fromSnapMeters,
        double toSnapMeters,
        int fixedSeconds,
        StationEntrance entrance
    ) {
        this(meters, source, geometry, fromSnapMeters, toSnapMeters, 0, fixedSeconds, entrance);
    }

    /** A path with no station entrance recorded. */
    public Footpath(
        double meters,
        FootpathSource source,
        List<GeoPoint> geometry,
        double fromSnapMeters,
        double toSnapMeters,
        int fixedSeconds
    ) {
        this(meters, source, geometry, fromSnapMeters, toSnapMeters, 0, fixedSeconds, null);
    }

    /** A path with no fixed (speed-independent) time. */
    public Footpath(
        double meters,
        FootpathSource source,
        List<GeoPoint> geometry,
        double fromSnapMeters,
        double toSnapMeters
    ) {
        this(meters, source, geometry, fromSnapMeters, toSnapMeters, 0, 0, null);
    }

    /** A path with a known length but no geometry or snapping (GTFS-derived or default). */
    public static Footpath synthetic(double meters, FootpathSource source) {
        return new Footpath(meters, source, List.of(), 0, 0, 0, 0, null);
    }

    public Footpath withFixedSeconds(int seconds) {
        return new Footpath(meters, source, geometry, fromSnapMeters, toSnapMeters, stationMeters, seconds, entrance);
    }

    /** Replaces the station-access part: equivalent meters (scales with speed) and fixed seconds. */
    public Footpath withStationAccess(double equivalentMeters, int fixed) {
        return new Footpath(meters, source, geometry, fromSnapMeters, toSnapMeters, equivalentMeters, fixed, entrance);
    }

    public Footpath withEntrance(StationEntrance stationEntrance) {
        return new Footpath(
            meters, source, geometry, fromSnapMeters, toSnapMeters, stationMeters, fixedSeconds, stationEntrance
        );
    }

    /** Everything timed at walking speed: the real path plus the station-access distance. */
    public double walkedMeters() {
        return meters + stationMeters;
    }

    public Footpath reversed() {
        return new Footpath(
            meters,
            source,
            geometry.reversed(),
            toSnapMeters,
            fromSnapMeters,
            stationMeters,
            fixedSeconds,
            entrance
        );
    }
}
