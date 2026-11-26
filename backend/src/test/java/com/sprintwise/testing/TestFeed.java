package com.sprintwise.testing;

import com.sprintwise.config.GtfsProperties;
import com.sprintwise.config.GtfsProperties.FeedProperties;
import com.sprintwise.gtfs.GtfsLoader;
import com.sprintwise.model.FeedScopedId;
import com.sprintwise.model.GtfsFeed;
import com.sprintwise.model.Route;
import com.sprintwise.model.ServiceCalendar;
import com.sprintwise.model.Stop;
import com.sprintwise.model.StopTime;
import com.sprintwise.model.TransferRule;
import com.sprintwise.model.Trip;
import com.sprintwise.raptor.RaptorNetwork;
import com.sprintwise.raptor.RaptorNetworkBuilder;
import com.sprintwise.service.TransitFeedCatalog;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Small fluent builder for programmatic GTFS feeds used by routing tests. */
public final class TestFeed {

    public static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
    public static final LocalDate MONDAY = LocalDate.of(2026, 8, 17);

    private final String feedId;
    private final Map<String, Stop> stops = new LinkedHashMap<>();
    private final List<Trip> trips = new ArrayList<>();
    private final List<StopTime> stopTimes = new ArrayList<>();
    private final LinkedHashSet<String> routes = new LinkedHashSet<>();
    private final List<TransferRule> transfers = new ArrayList<>();

    private TestFeed(String feedId) {
        this.feedId = feedId;
    }

    public static TestFeed feed(String feedId) {
        return new TestFeed(feedId);
    }

    public TestFeed station(String stopId, double lat, double lon) {
        stops.put(stopId, new Stop(id(feedId, stopId), stopId, lat, lon, 1, null));
        return this;
    }

    public TestFeed stop(String stopId, double lat, double lon) {
        return stop(stopId, lat, lon, null);
    }

    /** A boardable stop; {@code parent} is a station declared with {@link #station}. */
    public TestFeed stop(String stopId, double lat, double lon, String parent) {
        stops.put(stopId, new Stop(
            id(feedId, stopId), stopId, lat, lon, 0, parent == null ? null : id(feedId, parent)
        ));
        return this;
    }

    /** {@code stopsAndSeconds}: alternating stop ID and GTFS seconds since service-day start. */
    public TestFeed trip(String tripId, Object... stopsAndSeconds) {
        String routeId = "R_" + tripId;
        routes.add(routeId);
        trips.add(new Trip(id(feedId, tripId), id(feedId, routeId), id(feedId, "ALL"), tripId, "0"));
        for (int index = 0; index < stopsAndSeconds.length; index += 2) {
            String stopId = (String) stopsAndSeconds[index];
            int seconds = (Integer) stopsAndSeconds[index + 1];
            if (!stops.containsKey(stopId)) {
                stop(stopId, 40.0, -74.0);
            }
            stopTimes.add(new StopTime(id(feedId, tripId), id(feedId, stopId), index / 2 + 1, seconds, seconds));
        }
        return this;
    }

    public TestFeed transfer(TransferRule rule) {
        transfers.add(rule);
        return this;
    }

    public FeedScopedId id(String rawId) {
        return id(feedId, rawId);
    }

    public GtfsFeed build() {
        return new GtfsFeed(
            feedId,
            NEW_YORK,
            List.copyOf(stops.values()),
            routes.stream().map(route -> new Route(id(feedId, route), route, route, 1)).toList(),
            trips,
            stopTimes,
            List.of(new ServiceCalendar(
                id(feedId, "ALL"),
                EnumSet.allOf(DayOfWeek.class),
                MONDAY.minusDays(30),
                MONDAY.plusDays(30)
            )),
            List.of(),
            transfers
        );
    }

    public static TransitFeedCatalog catalog(GtfsFeed... feeds) {
        var byId = new TreeMap<String, GtfsFeed>();
        for (GtfsFeed feed : feeds) {
            byId.put(feed.feedId(), feed);
        }
        GtfsLoader loader = (ignored, feedId) -> byId.get(feedId);
        var properties = new GtfsProperties();
        properties.setFeeds(byId.keySet().stream()
            .map(feedId -> new FeedProperties(feedId, Path.of(feedId), true))
            .toList());
        return new TransitFeedCatalog(loader, properties);
    }

    public static RaptorNetwork network(GtfsFeed... feeds) {
        return new RaptorNetworkBuilder().build(catalog(feeds));
    }

    public static FeedScopedId id(String feedId, String rawId) {
        return new FeedScopedId(feedId, rawId);
    }

    public static Instant mondayAt(int hour, int minute, int second) {
        return ZonedDateTime.of(MONDAY, java.time.LocalTime.of(hour, minute, second), NEW_YORK).toInstant();
    }

    public static int seconds(int hour, int minute) {
        return hour * 3600 + minute * 60;
    }
}
