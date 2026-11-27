package com.sprintwise.walking;

import java.util.List;
import java.util.Objects;

/**
 * A speed-independent pedestrian path. SprintWise turns {@link #meters()} into
 * seconds with the requester's walking speed, then adds {@link #fixedSeconds()}.
 * Nothing here depends on speed, so one cached path serves every user.
 *
 * <p>{@code fixedSeconds} is time that does not shrink with walking speed. It
 * currently holds the provisional station entry/exit allowance (stairs and fare
 * control) added where a street walk enters or leaves a station; see
 * {@code sprintwise.walking.station-entry-exit-seconds}.</p>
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
        if (fixedSeconds < 0) {
            throw new IllegalArgumentException("Fixed footpath seconds must not be negative");
        }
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
        this(meters, source, geometry, fromSnapMeters, toSnapMeters, fixedSeconds, null);
    }

    /** A path with no fixed (speed-independent) time. */
    public Footpath(
        double meters,
        FootpathSource source,
        List<GeoPoint> geometry,
        double fromSnapMeters,
        double toSnapMeters
    ) {
        this(meters, source, geometry, fromSnapMeters, toSnapMeters, 0, null);
    }

    /** A path with a known length but no geometry or snapping (GTFS-derived or default). */
    public static Footpath synthetic(double meters, FootpathSource source) {
        return new Footpath(meters, source, List.of(), 0, 0, 0, null);
    }

    public Footpath withFixedSeconds(int seconds) {
        return new Footpath(meters, source, geometry, fromSnapMeters, toSnapMeters, seconds, entrance);
    }

    public Footpath withEntrance(StationEntrance stationEntrance) {
        return new Footpath(meters, source, geometry, fromSnapMeters, toSnapMeters, fixedSeconds, stationEntrance);
    }

    public Footpath reversed() {
        return new Footpath(
            meters,
            source,
            geometry.reversed(),
            toSnapMeters,
            fromSnapMeters,
            fixedSeconds,
            entrance
        );
    }
}
