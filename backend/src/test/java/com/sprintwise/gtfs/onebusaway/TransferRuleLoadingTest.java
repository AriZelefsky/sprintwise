package com.sprintwise.gtfs.onebusaway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sprintwise.gtfs.GtfsDiagnosticCode;
import com.sprintwise.gtfs.GtfsLoadException;
import com.sprintwise.model.FeedScopedId;
import com.sprintwise.model.GtfsFeed;
import com.sprintwise.model.TransferRule;
import com.sprintwise.model.TransferType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TransferRuleLoadingTest {

    private static final String FEED_ID = "syn";

    @Test
    void feedWithoutTransfersFileHasNoRules() throws Exception {
        GtfsFeed feed = new OneBusAwayGtfsLoader().load(fixture(), FEED_ID);
        assertTrue(feed.transfers().isEmpty());
    }

    @Test
    void mapsParentStopAndTripSpecificRulesIntoNamespacedRecords(@TempDir Path feedDirectory)
        throws Exception {
        copyFixtureTo(feedDirectory);
        Files.writeString(feedDirectory.resolve("transfers.txt"), String.join("\n",
            "from_stop_id,to_stop_id,from_trip_id,to_trip_id,transfer_type,min_transfer_time",
            "B_STATION,B_STATION,,,2,180",
            "A,A,,,2,300",
            "B_RED,B_RED,RED_EARLY,RED_LATE,1,",
            "C,A,,,3,",
            ""
        ));

        List<TransferRule> rules = new OneBusAwayGtfsLoader().load(feedDirectory, FEED_ID).transfers();

        assertEquals(4, rules.size());
        TransferRule station = find(rules, "B_STATION", "B_STATION");
        assertEquals(TransferType.MINIMUM_TIME, station.type());
        assertEquals(180, station.minTransferSeconds());
        assertEquals(300, find(rules, "A", "A").minTransferSeconds());
        TransferRule timed = find(rules, "B_RED", "B_RED");
        assertEquals(TransferType.TIMED, timed.type());
        assertEquals(id("RED_EARLY"), timed.fromTripId());
        assertEquals(id("RED_LATE"), timed.toTripId());
        assertNull(timed.minTransferSeconds());
        assertEquals(TransferType.NOT_POSSIBLE, find(rules, "C", "A").type());
    }

    @Test
    void rejectsMinimumTimeTransferWithoutATime(@TempDir Path feedDirectory) throws Exception {
        copyFixtureTo(feedDirectory);
        Files.writeString(feedDirectory.resolve("transfers.txt"),
            "from_stop_id,to_stop_id,transfer_type,min_transfer_time\nA,C,2,\n");

        GtfsLoadException exception = assertThrows(
            GtfsLoadException.class,
            () -> new OneBusAwayGtfsLoader().load(feedDirectory, FEED_ID)
        );

        assertEquals(GtfsDiagnosticCode.INVALID_TRANSFER, exception.diagnostic().code());
        assertEquals("transfers.txt", exception.diagnostic().sourceFile());
        assertEquals("min_transfer_time", exception.diagnostic().field());
    }

    @Test
    void rejectsTransferToAnUnknownStop(@TempDir Path feedDirectory) throws Exception {
        copyFixtureTo(feedDirectory);
        Files.writeString(feedDirectory.resolve("transfers.txt"),
            "from_stop_id,to_stop_id,transfer_type,min_transfer_time\nA,NOWHERE,2,60\n");

        GtfsLoadException exception = assertThrows(
            GtfsLoadException.class,
            () -> new OneBusAwayGtfsLoader().load(feedDirectory, FEED_ID)
        );

        assertTrue(
            exception.diagnostic().code() == GtfsDiagnosticCode.MISSING_REQUIRED_REFERENCE
                || exception.diagnostic().code() == GtfsDiagnosticCode.READ_FAILURE,
            exception::getMessage
        );
    }

    private static TransferRule find(List<TransferRule> rules, String from, String to) {
        return rules.stream()
            .filter(rule -> rule.fromStopId().equals(id(from)) && rule.toStopId().equals(id(to)))
            .findFirst()
            .orElseThrow();
    }

    private static FeedScopedId id(String rawId) {
        return new FeedScopedId(FEED_ID, rawId);
    }

    private static Path fixture() throws Exception {
        return Path.of(TransferRuleLoadingTest.class.getClassLoader()
            .getResource("fixtures/synthetic-gtfs").toURI());
    }

    private static void copyFixtureTo(Path destination) throws Exception {
        try (var files = Files.list(fixture())) {
            for (Path source : files.filter(Files::isRegularFile).toList()) {
                Files.copy(source, destination.resolve(source.getFileName()));
            }
        }
    }
}
