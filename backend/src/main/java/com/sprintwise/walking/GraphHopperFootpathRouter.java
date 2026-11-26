package com.sprintwise.walking;

import static com.graphhopper.json.Statement.Else;
import static com.graphhopper.json.Statement.If;
import static com.graphhopper.json.Statement.Op.LIMIT;
import static com.graphhopper.json.Statement.Op.MULTIPLY;

import com.graphhopper.GHRequest;
import com.graphhopper.GHResponse;
import com.graphhopper.GraphHopper;
import com.graphhopper.ResponsePath;
import com.graphhopper.config.Profile;
import com.graphhopper.routing.ev.Subnetwork;
import com.graphhopper.routing.util.DefaultSnapFilter;
import com.graphhopper.routing.util.EdgeFilter;
import com.graphhopper.storage.index.Snap;
import com.graphhopper.util.CustomModel;
import com.graphhopper.util.PMap;
import com.graphhopper.util.PointList;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Embedded GraphHopper foot routing on the frozen OSM extract.
 *
 * <p>The first start imports {@code nyc-metro.osm.pbf} into a graph cache
 * directory; later starts load that cache. GraphHopper owns the path, its
 * length, its geometry, and snapping. Its own travel-time estimate is ignored:
 * SprintWise applies the user's speed to the returned meters.</p>
 *
 * <p>The custom model is GraphHopper's bundled {@code foot.json} minus its
 * Germany-only bridleway rule, which would require the {@code country} encoded
 * value and its boundary data.</p>
 */
public final class GraphHopperFootpathRouter implements FootpathRouter, AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(GraphHopperFootpathRouter.class);
    private static final String PROFILE = "foot";
    private static final String ENCODED_VALUES =
        "foot_access, foot_priority, foot_average_speed, foot_road_access, hike_rating";

    private final GraphHopper hopper;
    private final EdgeFilter snapFilter;

    public GraphHopperFootpathRouter(Path osmFile, Path graphCacheDirectory) {
        Objects.requireNonNull(osmFile, "osmFile");
        Objects.requireNonNull(graphCacheDirectory, "graphCacheDirectory");
        Path osm = osmFile.toAbsolutePath().normalize();
        Path cache = graphCacheDirectory.toAbsolutePath().normalize();
        boolean cached = Files.isDirectory(cache) && Files.exists(cache.resolve("properties"));
        if (!cached && !Files.isRegularFile(osm)) {
            throw new IllegalStateException("OSM extract not found at " + osm);
        }

        Instant started = Instant.now();
        LOG.info(
            cached ? "Loading GraphHopper foot graph from {}" : "Importing {} into GraphHopper foot graph {} (one-time; may take minutes)",
            cached ? cache : osm,
            cache
        );
        var hopper = new GraphHopper();
        hopper.setOSMFile(osm.toString());
        hopper.setGraphHopperLocation(cache.toString());
        hopper.setEncodedValuesString(ENCODED_VALUES);
        hopper.setProfiles(new Profile(PROFILE).setCustomModel(footModel()));
        hopper.importOrLoad();
        this.hopper = hopper;
        this.snapFilter = new DefaultSnapFilter(
            hopper.createWeighting(hopper.getProfile(PROFILE), new PMap()),
            hopper.getEncodingManager().getBooleanEncodedValue(Subnetwork.key(PROFILE))
        );
        LOG.info(
            "GraphHopper foot graph ready in {} s ({} nodes, {} edges)",
            Duration.between(started, Instant.now()).toSeconds(),
            hopper.getBaseGraph().getNodes(),
            hopper.getBaseGraph().getEdges()
        );
    }

    static CustomModel footModel() {
        return new CustomModel()
            .addToPriority(If("!foot_access || hike_rating >= 2", MULTIPLY, "0"))
            .addToPriority(Else(MULTIPLY, "foot_priority"))
            .addToPriority(If("foot_road_access == PRIVATE", MULTIPLY, "0.1"))
            .addToSpeed(If("true", LIMIT, "foot_average_speed"));
    }

    @Override
    public Optional<Footpath> route(WalkEndpoint from, WalkEndpoint to) {
        GeoPoint a = from.point();
        GeoPoint b = to.point();
        var request = new GHRequest(a.latitude(), a.longitude(), b.latitude(), b.longitude())
            .setProfile(PROFILE)
            .putHint("instructions", false)
            .putHint("calc_points", true);
        GHResponse response = hopper.route(request);
        if (response.hasErrors()) {
            return Optional.empty();
        }
        ResponsePath best = response.getBest();
        PointList points = best.getPoints();
        var geometry = new ArrayList<GeoPoint>(points.size());
        for (int index = 0; index < points.size(); index++) {
            geometry.add(new GeoPoint(points.getLat(index), points.getLon(index)));
        }
        return Optional.of(new Footpath(
            best.getDistance(),
            FootpathSource.GRAPHHOPPER,
            geometry,
            snapMeters(a),
            snapMeters(b)
        ));
    }

    /** Distance from the point to the walkable street graph, or infinity when unsnappable. */
    public double snapMeters(GeoPoint point) {
        Snap snap = hopper.getLocationIndex().findClosest(
            point.latitude(),
            point.longitude(),
            snapFilter
        );
        return snap.isValid() ? snap.getQueryDistance() : Double.POSITIVE_INFINITY;
    }

    /** Snap distances for many points; useful for startup diagnostics. */
    public List<Double> snapMeters(List<GeoPoint> points) {
        return points.stream().map(this::snapMeters).toList();
    }

    @Override
    public void close() {
        hopper.close();
    }
}
