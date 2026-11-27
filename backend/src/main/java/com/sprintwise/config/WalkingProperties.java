package com.sprintwise.config;

import java.nio.file.Path;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Pedestrian routing and transfer configuration ({@code sprintwise.walking.*}).
 *
 * <p>Straight-line limits only choose candidates cheaply; the routed GraphHopper
 * length must then fit inside the matching {@code *PathMeters} limit.</p>
 */
@ConfigurationProperties(prefix = "sprintwise.walking")
public final class WalkingProperties {

    /** When false, no GraphHopper graph is loaded and coordinate requests fail with 503. */
    private boolean enabled = true;
    private Path osmPath = Path.of("../data/nyc-metro.osm.pbf");
    /** Derived GraphHopper cache; built once from {@link #osmPath}, never part of the frozen snapshot. */
    private Path graphCachePath = Path.of("../data/graphhopper-foot");

    /** Default user walking speed. 1.33 m/s matches OTP's default, which keeps golden comparisons fair. */
    private double defaultSpeedMetersPerSecond = 1.33;

    private double maxAccessMeters = 1_000;
    private double maxAccessPathMeters = 1_600;
    private double maxEgressMeters = 1_000;
    private double maxEgressPathMeters = 1_600;
    /** Street transfers are considered between stations at most this far apart in a straight line. */
    private double maxTransferMeters = 500;
    private double maxTransferPathMeters = 800;
    /** A walk-only itinerary is offered when origin and destination are at most this far apart. */
    private double maxDirectWalkMeters = 3_000;

    /**
     * The walking speed assumed by GTFS {@code min_transfer_time}. A published
     * transfer time becomes an equivalent distance (seconds times this speed), so a
     * faster or slower user scales it like any other walk.
     */
    private double gtfsReferenceSpeedMetersPerSecond = 1.33;
    /** Platform change inside one parent station when GTFS publishes no rule (at the reference speed). */
    private int defaultInStationTransferSeconds = 120;

    /**
     * Minimum time to step off one vehicle and onto another at the same stop when GTFS
     * names no time for that stop (at the reference speed). Zero reproduces the
     * Stage 2 rule that a departure in the same second as the arrival is catchable.
     */
    private int defaultSameStopReboardSeconds = 60;

    /**
     * Station entry/exit at each station end of a street walk, split per
     * docs/STATION-ACCESS-ASSUMPTIONS.md into an equivalent walking distance (stairs,
     * passages, escalators: scales with speed, sprintable in Phase 6) and fixed
     * seconds (fare gate, elevators: never shortened). Added once to access and
     * egress walks (not when the endpoint is the station itself) and twice to street
     * transfers between stations. The default is the "normal underground subway"
     * class, one size for every station until 4.4 assigns classes: 50 s of walking at
     * 1.33 m/s (66.5 m) plus a 10 s fare gate, 60 s in total at the reference speed.
     */
    private double stationEntryExitMeters = 66.5;
    private int stationEntryExitFixedSeconds = 10;

    /**
     * Provisional fixed floor on every change of vehicle, walked or same-stop,
     * including GTFS rules of 0 s. Timed (held) transfers are exempt.
     */
    private int minimumTransferSeconds = 30;

    /** Phase 4.3: route walks to OSM station entrances instead of station/platform points. */
    private boolean useStationEntrances = true;
    /** Derived cache of entrances read from {@link #osmPath}; rebuilt when the OSM file changes. */
    private Path entranceCachePath = Path.of("../data/station-entrances.csv");
    /** An entrance belongs to its nearest station within this straight-line distance. */
    private double maxEntranceDistanceMeters = 150;
    /**
     * ...and to any other station within this margin of that nearest distance. Default 0
     * (nearest only): sharing gave separate stations a common entrance (Chambers St A/C/E
     * and 1/2/3, Penn LIRR and 34 St-Penn) and so 0 m street transfers between them.
     * Real complexes are already linked by published GTFS transfers.
     */
    private double entranceTieMarginMeters = 0;
    /** Access/egress routes this many of a station's entrances nearest the endpoint and keeps the shortest. */
    private int entrancesRoutedPerStation = 3;

    /**
     * Phase 4.4: entry/exit time per station by type. Subway types come from this frozen
     * copy of the MTA open-data "Subway Stations" dataset (Structure column); LIRR
     * stations default to open-air; both are overridden by station-type-overrides.csv.
     */
    private boolean useStationTypes = true;
    private Path mtaStationsPath = Path.of("../data/mta-stations/mta-subway-stations.csv");

    /** Snaps farther than this from the street graph are reported as warnings. */
    private double snapWarningMeters = 50;
    private int footpathCacheEntries = 200_000;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public Path getOsmPath() {
        return osmPath;
    }

    public void setOsmPath(Path osmPath) {
        this.osmPath = osmPath;
    }

    public Path getGraphCachePath() {
        return graphCachePath;
    }

    public void setGraphCachePath(Path graphCachePath) {
        this.graphCachePath = graphCachePath;
    }

    public double getDefaultSpeedMetersPerSecond() {
        return defaultSpeedMetersPerSecond;
    }

    public void setDefaultSpeedMetersPerSecond(double defaultSpeedMetersPerSecond) {
        this.defaultSpeedMetersPerSecond = defaultSpeedMetersPerSecond;
    }

    public double getMaxAccessMeters() {
        return maxAccessMeters;
    }

    public void setMaxAccessMeters(double maxAccessMeters) {
        this.maxAccessMeters = maxAccessMeters;
    }

    public double getMaxAccessPathMeters() {
        return maxAccessPathMeters;
    }

    public void setMaxAccessPathMeters(double maxAccessPathMeters) {
        this.maxAccessPathMeters = maxAccessPathMeters;
    }

    public double getMaxEgressMeters() {
        return maxEgressMeters;
    }

    public void setMaxEgressMeters(double maxEgressMeters) {
        this.maxEgressMeters = maxEgressMeters;
    }

    public double getMaxEgressPathMeters() {
        return maxEgressPathMeters;
    }

    public void setMaxEgressPathMeters(double maxEgressPathMeters) {
        this.maxEgressPathMeters = maxEgressPathMeters;
    }

    public double getMaxTransferMeters() {
        return maxTransferMeters;
    }

    public void setMaxTransferMeters(double maxTransferMeters) {
        this.maxTransferMeters = maxTransferMeters;
    }

    public double getMaxTransferPathMeters() {
        return maxTransferPathMeters;
    }

    public void setMaxTransferPathMeters(double maxTransferPathMeters) {
        this.maxTransferPathMeters = maxTransferPathMeters;
    }

    public double getMaxDirectWalkMeters() {
        return maxDirectWalkMeters;
    }

    public void setMaxDirectWalkMeters(double maxDirectWalkMeters) {
        this.maxDirectWalkMeters = maxDirectWalkMeters;
    }

    public double getGtfsReferenceSpeedMetersPerSecond() {
        return gtfsReferenceSpeedMetersPerSecond;
    }

    public void setGtfsReferenceSpeedMetersPerSecond(double gtfsReferenceSpeedMetersPerSecond) {
        this.gtfsReferenceSpeedMetersPerSecond = gtfsReferenceSpeedMetersPerSecond;
    }

    public int getDefaultInStationTransferSeconds() {
        return defaultInStationTransferSeconds;
    }

    public void setDefaultInStationTransferSeconds(int defaultInStationTransferSeconds) {
        this.defaultInStationTransferSeconds = defaultInStationTransferSeconds;
    }

    public int getDefaultSameStopReboardSeconds() {
        return defaultSameStopReboardSeconds;
    }

    public void setDefaultSameStopReboardSeconds(int defaultSameStopReboardSeconds) {
        this.defaultSameStopReboardSeconds = defaultSameStopReboardSeconds;
    }

    public double getStationEntryExitMeters() {
        return stationEntryExitMeters;
    }

    public void setStationEntryExitMeters(double stationEntryExitMeters) {
        this.stationEntryExitMeters = stationEntryExitMeters;
    }

    public int getStationEntryExitFixedSeconds() {
        return stationEntryExitFixedSeconds;
    }

    public void setStationEntryExitFixedSeconds(int stationEntryExitFixedSeconds) {
        this.stationEntryExitFixedSeconds = stationEntryExitFixedSeconds;
    }

    public int getMinimumTransferSeconds() {
        return minimumTransferSeconds;
    }

    public void setMinimumTransferSeconds(int minimumTransferSeconds) {
        this.minimumTransferSeconds = minimumTransferSeconds;
    }

    public boolean isUseStationEntrances() {
        return useStationEntrances;
    }

    public void setUseStationEntrances(boolean useStationEntrances) {
        this.useStationEntrances = useStationEntrances;
    }

    public Path getEntranceCachePath() {
        return entranceCachePath;
    }

    public void setEntranceCachePath(Path entranceCachePath) {
        this.entranceCachePath = entranceCachePath;
    }

    public double getMaxEntranceDistanceMeters() {
        return maxEntranceDistanceMeters;
    }

    public void setMaxEntranceDistanceMeters(double maxEntranceDistanceMeters) {
        this.maxEntranceDistanceMeters = maxEntranceDistanceMeters;
    }

    public double getEntranceTieMarginMeters() {
        return entranceTieMarginMeters;
    }

    public void setEntranceTieMarginMeters(double entranceTieMarginMeters) {
        this.entranceTieMarginMeters = entranceTieMarginMeters;
    }

    public int getEntrancesRoutedPerStation() {
        return entrancesRoutedPerStation;
    }

    public void setEntrancesRoutedPerStation(int entrancesRoutedPerStation) {
        this.entrancesRoutedPerStation = entrancesRoutedPerStation;
    }

    public boolean isUseStationTypes() {
        return useStationTypes;
    }

    public void setUseStationTypes(boolean useStationTypes) {
        this.useStationTypes = useStationTypes;
    }

    public Path getMtaStationsPath() {
        return mtaStationsPath;
    }

    public void setMtaStationsPath(Path mtaStationsPath) {
        this.mtaStationsPath = mtaStationsPath;
    }

    public double getSnapWarningMeters() {
        return snapWarningMeters;
    }

    public void setSnapWarningMeters(double snapWarningMeters) {
        this.snapWarningMeters = snapWarningMeters;
    }

    public int getFootpathCacheEntries() {
        return footpathCacheEntries;
    }

    public void setFootpathCacheEntries(int footpathCacheEntries) {
        this.footpathCacheEntries = footpathCacheEntries;
    }
}
