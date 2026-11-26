package com.sprintwise.walking;

/** Where a footpath's length came from. */
public enum FootpathSource {
    /** Routed on the OSM street graph by GraphHopper. */
    GRAPHHOPPER,
    /**
     * Derived from a GTFS {@code min_transfer_time}: the published seconds times the
     * configured reference walking speed, so the transfer scales with the user's speed.
     */
    GTFS_TRANSFER,
    /** Default in-station platform change where neither GTFS nor the street graph says more. */
    IN_STATION_DEFAULT,
    /** Supplied by a test fixture in place of GraphHopper. */
    FIXTURE
}
