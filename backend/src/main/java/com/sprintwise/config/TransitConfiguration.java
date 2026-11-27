package com.sprintwise.config;

import com.sprintwise.diagnostics.StationSnapReport;
import com.sprintwise.gtfs.GtfsLoader;
import com.sprintwise.gtfs.onebusaway.OneBusAwayGtfsLoader;
import com.sprintwise.raptor.RaptorNetwork;
import com.sprintwise.raptor.RaptorNetworkBuilder;
import com.sprintwise.raptor.RaptorTransferGraph;
import com.sprintwise.service.JourneyPlanner;
import com.sprintwise.service.RaptorRoutingService;
import com.sprintwise.service.TransitFeedCatalog;
import com.sprintwise.transfer.StationAccess;
import com.sprintwise.transfer.StationEntrances;
import com.sprintwise.transfer.Stations;
import com.sprintwise.transfer.TransferGraphBuilder;
import com.sprintwise.walking.CachingFootpathRouter;
import com.sprintwise.walking.GraphHopperFootpathRouter;
import com.sprintwise.walking.OsmEntranceReader;
import com.sprintwise.walking.WalkingNetwork;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.ConfigurationPropertiesBinding;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({GtfsProperties.class, WalkingProperties.class})
public class TransitConfiguration {

    private static final Logger LOG = LoggerFactory.getLogger(TransitConfiguration.class);

    /** Static so it is registered before any {@code @ConfigurationProperties} bean binds. */
    @Bean
    @ConfigurationPropertiesBinding
    static FilesystemPathConverter filesystemPathConverter() {
        return new FilesystemPathConverter();
    }

    @Bean
    GtfsLoader gtfsLoader() {
        return new OneBusAwayGtfsLoader();
    }

    @Bean
    TransitFeedCatalog transitFeedCatalog(GtfsLoader loader, GtfsProperties properties) {
        return new TransitFeedCatalog(loader, properties);
    }

    @Bean
    RaptorNetwork raptorNetwork(TransitFeedCatalog catalog) {
        return new RaptorNetworkBuilder().build(catalog);
    }

    /**
     * Loads (or, the first time, imports) the GraphHopper foot graph. A missing or
     * broken OSM graph leaves walking unavailable instead of failing startup.
     */
    @Bean(destroyMethod = "close")
    WalkingNetwork walkingNetwork(WalkingProperties walking) {
        if (!walking.isEnabled()) {
            return WalkingNetwork.unavailable("disabled by sprintwise.walking.enabled=false");
        }
        try {
            var graphHopper = new GraphHopperFootpathRouter(
                walking.getOsmPath(),
                walking.getGraphCachePath()
            );
            return WalkingNetwork.available(
                new CachingFootpathRouter(graphHopper, walking.getFootpathCacheEntries()),
                graphHopper,
                graphHopper
            );
        } catch (RuntimeException exception) {
            LOG.error("GraphHopper foot routing is unavailable: {}", exception.getMessage(), exception);
            return WalkingNetwork.unavailable(exception.getMessage());
        }
    }

    /**
     * Phase 4.2: measures every served station's distance to the walkable street
     * graph once and logs the outliers. Absent when walking is unavailable.
     */
    @Bean
    StationSnapReport stationSnapReport(
        RaptorNetwork network,
        WalkingNetwork walkingNetwork,
        WalkingProperties walking
    ) {
        StationSnapReport report = walkingNetwork.snapper()
            .map(snapper -> StationSnapReport.measure(network, snapper, walking.getSnapWarningMeters()))
            .orElseGet(() -> StationSnapReport.unavailable(
                walkingNetwork.unavailableReason().orElse("no snap-capable street graph")
            ));
        return report.log();
    }

    @Bean
    Stations stations(RaptorNetwork network) {
        return Stations.of(network);
    }

    /**
     * Phase 4.3: OSM station entrances assigned to stations. Empty (walks use
     * station/platform points) when walking or entrances are disabled, or the OSM
     * extract cannot be read.
     */
    @Bean
    StationEntrances stationEntrances(
        Stations stations,
        WalkingNetwork walkingNetwork,
        WalkingProperties walking
    ) {
        if (!walkingNetwork.isAvailable() || !walking.isUseStationEntrances()) {
            return StationEntrances.none();
        }
        try {
            return StationEntrances.assign(
                stations,
                OsmEntranceReader.read(walking.getOsmPath(), walking.getEntranceCachePath()),
                walking.getMaxEntranceDistanceMeters(),
                walking.getEntranceTieMarginMeters()
            );
        } catch (RuntimeException exception) {
            LOG.error("Station entrances unavailable; walks use station points: {}", exception.getMessage(), exception);
            return StationEntrances.none();
        }
    }

    /** Phase 4.4: entry/exit time per station by type; the configured default when disabled. */
    @Bean
    StationAccess stationAccess(Stations stations, WalkingProperties walking) {
        if (!walking.isUseStationTypes()) {
            return StationAccess.uniform(walking.getStationEntryExitMeters(), walking.getStationEntryExitFixedSeconds());
        }
        Path mta = walking.getMtaStationsPath();
        if (!Files.isRegularFile(mta)) {
            LOG.warn("MTA stations dataset not found at {}; subway stations use the default entry/exit time", mta);
        }
        return StationAccess.load(
            stations,
            Files.isRegularFile(mta) ? Optional.of(mta) : Optional.empty(),
            walking.getGtfsReferenceSpeedMetersPerSecond(),
            walking.getStationEntryExitMeters(),
            walking.getStationEntryExitFixedSeconds()
        );
    }

    @Bean
    RaptorTransferGraph raptorTransferGraph(
        Stations stations,
        WalkingNetwork walkingNetwork,
        StationEntrances entrances,
        StationAccess access,
        WalkingProperties walking
    ) {
        return new TransferGraphBuilder(TransferGraphBuilder.Settings.from(walking))
            .build(stations, walkingNetwork.router(), entrances, access);
    }

    @Bean
    RaptorRoutingService raptorRoutingService(
        TransitFeedCatalog catalog,
        RaptorNetwork network,
        RaptorTransferGraph transfers,
        WalkingProperties walking
    ) {
        return new RaptorRoutingService(
            catalog,
            network,
            transfers,
            walking.getDefaultSpeedMetersPerSecond()
        );
    }

    @Bean
    JourneyPlanner journeyPlanner(
        TransitFeedCatalog catalog,
        RaptorNetwork network,
        RaptorTransferGraph transfers,
        WalkingNetwork walkingNetwork,
        WalkingProperties walking,
        StationEntrances entrances,
        StationAccess access
    ) {
        return new JourneyPlanner(catalog, network, transfers, walkingNetwork, walking, entrances, access);
    }
}
