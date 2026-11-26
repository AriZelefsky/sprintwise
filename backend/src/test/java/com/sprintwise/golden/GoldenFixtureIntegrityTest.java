package com.sprintwise.golden;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class GoldenFixtureIntegrityTest {

    private static final String FIXTURE = "fixtures/synthetic-gtfs/";

    @Test
    void syntheticFeedContainsTheExpectedNetwork() throws Exception {
        assertEquals(
            Set.of("A", "B_STATION", "B_RED", "B_BLUE", "C"),
            values(FIXTURE + "stops.txt", "stop_id")
        );
        assertEquals(
            Set.of(
                "RED_EARLY",
                "RED_LATE",
                "BLUE_EARLY",
                "BLUE_LATE",
                "DIRECT_SLOW",
                "NIGHT",
                "SPECIAL_ONLY",
                "WEEKEND_ONLY"
            ),
            values(FIXTURE + "trips.txt", "trip_id")
        );
    }

    @Test
    void syntheticFeedContainsAfterMidnightAndExceptionOnlyService() throws Exception {
        String stopTimes = Files.readString(resource(FIXTURE + "stop_times.txt"));
        String calendarDates = Files.readString(resource(FIXTURE + "calendar_dates.txt"));

        assertTrue(stopTimes.contains("NIGHT,24:05:00,24:05:00,A,1"));
        assertTrue(stopTimes.contains("NIGHT,24:15:00,24:15:00,C,2"));
        assertTrue(calendarDates.contains("SPECIAL,20260813,1"));
        assertTrue(calendarDates.contains("DIRECT_CASE,20260813,1"));
        assertTrue(calendarDates.contains("WEEKDAY,20260818,2"));
    }

    @Test
    void mockFootpathsProduceTheDocumentedExactDurations() throws Exception {
        List<String> rows = Files.readAllLines(resource(FIXTURE + "mock-graphhopper-footpaths.csv"));

        assertTrue(rows.contains("START,A,240,ACCESS"));
        assertTrue(rows.contains("B_RED,B_BLUE,120,TRANSFER"));
        assertTrue(rows.contains("C,END,180,EGRESS"));

        assertEquals(240, secondsAtSpeed(240, 1));
        assertEquals(80, secondsAtSpeed(240, 3));
        assertEquals(120, secondsAtSpeed(120, 1));
        assertEquals(40, secondsAtSpeed(120, 3));
        assertEquals(180, secondsAtSpeed(180, 1));
        assertEquals(60, secondsAtSpeed(180, 3));
    }

    @Test
    void normalizedRealBaselineContainsAllStableCaseIds() throws Exception {
        String baseline = Files.readString(resource("golden/otp-real-baseline.json"));

        for (int i = 1; i <= 22; i++) {
            assertTrue(baseline.contains(String.format("\"id\": \"NYC-%02d\"", i)));
        }
        for (int i = 1; i <= 10; i++) {
            assertTrue(baseline.contains(String.format("\"id\": \"PER-%02d\"", i)), "personal-experience case");
        }
    }

    @Test
    void otpBandsAndReviewedSprintwiseResultsCoverEveryCaseConsistently() throws Exception {
        var mapper = new ObjectMapper();
        Map<String, JsonNode> baseline = byId(mapper.readTree(resource("golden/otp-real-baseline.json").toFile()));
        Map<String, JsonNode> bands = byId(mapper.readTree(resource("golden/otp-real-bands.json").toFile()));
        Map<String, JsonNode> expected = byId(
            mapper.readTree(resource("golden/sprintwise-real-expected.json").toFile())
        );

        assertEquals(baseline.keySet(), bands.keySet(), "every case needs both OTP reference runs");
        assertEquals(baseline.keySet(), expected.keySet(), "every case needs a reviewed SprintWise result");
        for (String id : baseline.keySet()) {
            JsonNode band = bands.get(id);
            JsonNode review = expected.get(id);
            OffsetDateTime cautious = OffsetDateTime.parse(band.path("cautious").path("end").asText());
            OffsetDateTime minimal = OffsetDateTime.parse(band.path("minimal").path("end").asText());
            OffsetDateTime reviewed = OffsetDateTime.parse(review.path("arrival").asText());
            assertTrue(!minimal.isAfter(cautious), id + ": minimal OTP must not arrive after cautious OTP");
            assertTrue(!reviewed.isAfter(cautious), id + ": a reviewed result may never be later than cautious OTP");
            assertTrue(
                review.path("transitRouteIds").isArray(),
                id + ": reviewed routes missing (an empty list means walk only)"
            );
            assertTrue(!review.path("review").asText().isBlank(), id + ": review note missing");
            if (review.has("minimalBandAllowanceSeconds")) {
                assertTrue(
                    !review.path("allowanceReason").asText().isBlank(),
                    id + ": every minimal-band allowance needs a written reason"
                );
            }
        }
    }

    private static Map<String, JsonNode> byId(JsonNode document) {
        var result = new HashMap<String, JsonNode>();
        document.path("cases").forEach(node -> result.put(node.path("id").asText(), node));
        return result;
    }

    private static int secondsAtSpeed(int meters, int metersPerSecond) {
        return meters / metersPerSecond;
    }

    private static Set<String> values(String file, String column) throws Exception {
        List<String> lines = Files.readAllLines(resource(file));
        List<String> header = Arrays.asList(lines.getFirst().split(",", -1));
        int columnIndex = header.indexOf(column);
        assertTrue(columnIndex >= 0, () -> "Missing column " + column + " in " + file);

        return lines.stream()
            .skip(1)
            .filter(line -> !line.isBlank())
            .map(line -> line.split(",", -1)[columnIndex])
            .collect(Collectors.toSet());
    }

    private static Path resource(String name) throws URISyntaxException, IOException {
        var resource = GoldenFixtureIntegrityTest.class.getClassLoader().getResource(name);
        if (resource == null) {
            throw new IOException("Missing test resource: " + name);
        }
        return Path.of(resource.toURI());
    }
}
