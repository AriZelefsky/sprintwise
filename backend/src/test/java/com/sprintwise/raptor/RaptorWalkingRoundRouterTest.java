package com.sprintwise.raptor;

import static com.sprintwise.testing.TestFeed.id;
import static com.sprintwise.testing.TestFeed.mondayAt;
import static com.sprintwise.testing.TestFeed.seconds;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sprintwise.model.FeedScopedId;
import com.sprintwise.testing.TestFeed;
import com.sprintwise.walking.Footpath;
import com.sprintwise.walking.FootpathSource;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Phase 3 semantics: transfer walks, reboarding slack, timed transfers, access and egress. */
class RaptorWalkingRoundRouterTest {

    /*
     * T1: A 08:00 -> B 08:10      T2: C 08:12 -> D 08:20
     * SAME_EARLY: B 08:11 -> E 08:20   SAME_LATE: B 08:15 -> E 08:25
     * DE: D 08:30 -> F 08:40 (only reachable by chaining walks B->C->D, which is illegal)
     */
    private final RaptorNetwork network = TestFeed.network(TestFeed.feed("t")
        .trip("T1", "A", seconds(8, 0), "B", seconds(8, 10))
        .trip("T2", "C", seconds(8, 12), "D", seconds(8, 20))
        .trip("SAME_EARLY", "B", seconds(8, 11), "E", seconds(8, 20))
        .trip("SAME_LATE", "B", seconds(8, 15), "E", seconds(8, 25))
        .trip("GH", "G", seconds(8, 30), "H", seconds(8, 40))
        .build());

    private final Instant query = mondayAt(7, 59, 0);

    @Test
    void aTransferWalkConnectsDifferentStopsAndScalesWithWalkingSpeed() {
        RaptorRoundRouter router = router(graph().addTransfer(walk("B", "C", 60)));

        RaptorJourney brisk = journey(router.route(id("t", "A"), id("t", "D"), query, 2, 1.0));
        assertEquals(mondayAt(8, 20, 0), brisk.arrivalInstant());
        assertEquals(List.of("T1", "T2"), tripIds(brisk));
        RaptorWalkLeg transfer = assertInstanceOf(RaptorWalkLeg.class, brisk.legs().get(1));
        assertEquals(RaptorWalkLeg.Kind.TRANSFER, transfer.kind());
        assertEquals(id("t", "B"), transfer.fromStopId());
        assertEquals(id("t", "C"), transfer.toStopId());
        assertEquals(60, transfer.durationSeconds());
        assertEquals(mondayAt(8, 10, 0), transfer.departureInstant());

        // 60 m at 0.5 m/s is 120 s: arrives exactly at the 08:12 departure, which is catchable.
        assertTrue(router.route(id("t", "A"), id("t", "D"), query, 2, 0.5).destinationReachable());
        // 60 m at 0.4 m/s is 150 s: the only C departure is missed.
        assertFalse(router.route(id("t", "A"), id("t", "D"), query, 2, 0.4).destinationReachable());
    }

    @Test
    void sameStopReboardSlackCanMissATightConnection() {
        RaptorRoundRouter noSlack = router(graph());
        RaptorRoundRouter slack = router(graph().sameStopReboardMeters(index("B"), 120));

        assertEquals(List.of("T1", "SAME_EARLY"), tripIds(journey(noSlack.route(id("t", "A"), id("t", "E"), query, 2, 1.0))));
        RaptorJourney withSlack = journey(slack.route(id("t", "A"), id("t", "E"), query, 2, 1.0));
        assertEquals(List.of("T1", "SAME_LATE"), tripIds(withSlack));
        assertTrue(withSlack.walkLegs().isEmpty(), "same-stop reboarding is a wait, not a walk leg");
    }

    @Test
    void aTimedTripTransferWaivesTheReboardSlackOnlyForTheNamedTrip() {
        int t1 = network.tripIndex(id("t", "T1")).orElseThrow();
        int early = network.tripIndex(id("t", "SAME_EARLY")).orElseThrow();
        RaptorRoundRouter router = router(graph()
            .sameStopReboardMeters(index("B"), 600)
            .addTimedTransfer(index("B"), t1, early));

        assertEquals(List.of("T1", "SAME_EARLY"), tripIds(journey(router.route(id("t", "A"), id("t", "E"), query, 2, 1.0))));
    }

    @Test
    void theMinimumTransferFloorAppliesToZeroLengthEdgesAndSameStopButNotTimedTransfers() {
        // T1 reaches B at 08:10; SAME_EARLY leaves B at 08:11, so 60 s is the most a change can take.
        RaptorRoundRouter tooTight = router(graph().minimumTransferSeconds(61));
        assertEquals(List.of("T1", "SAME_LATE"), tripIds(journey(tooTight.route(id("t", "A"), id("t", "E"), query, 2, 1.0))));
        RaptorRoundRouter justEnough = router(graph().minimumTransferSeconds(60));
        assertEquals(List.of("T1", "SAME_EARLY"), tripIds(journey(justEnough.route(id("t", "A"), id("t", "E"), query, 2, 1.0))));

        int t1 = network.tripIndex(id("t", "T1")).orElseThrow();
        int early = network.tripIndex(id("t", "SAME_EARLY")).orElseThrow();
        RaptorRoundRouter timed = router(graph().minimumTransferSeconds(300).addTimedTransfer(index("B"), t1, early));
        assertEquals(List.of("T1", "SAME_EARLY"), tripIds(journey(timed.route(id("t", "A"), id("t", "E"), query, 2, 1.0))));

        // A 0 m edge B->C (like an MTA 0 s rule) still takes the floor: 08:10 + 150 s misses C at 08:12.
        RaptorRoundRouter floored = router(graph().minimumTransferSeconds(150).addTransfer(walk("B", "C", 0)));
        assertFalse(floored.route(id("t", "A"), id("t", "D"), query, 2, 1.0).destinationReachable());
        RaptorRoundRouter unfloored = router(graph().addTransfer(walk("B", "C", 0)));
        RaptorJourney zero = journey(unfloored.route(id("t", "A"), id("t", "D"), query, 2, 1.0));
        assertEquals(0, assertInstanceOf(RaptorWalkLeg.class, zero.legs().get(1)).durationSeconds());
    }

    @Test
    void fixedFootpathSecondsAreAddedAfterSpeedScaling() {
        RaptorRoundRouter router = router(graph().addTransfer(new RaptorTransfer(
            index("B"), index("C"), Footpath.synthetic(60, FootpathSource.FIXTURE).withFixedSeconds(60)
        )));
        // 60 m at 1 m/s plus 60 s fixed = 120 s: 08:12 exactly, still catchable; at 0.9 m/s it is missed.
        assertTrue(router.route(id("t", "A"), id("t", "D"), query, 2, 1.0).destinationReachable());
        assertFalse(router.route(id("t", "A"), id("t", "D"), query, 2, 0.9).destinationReachable());
    }

    @Test
    void walksNeverChainEvenWhenTwoEdgesWouldConnect() {
        RaptorRoundRouter router = router(graph()
            .addTransfer(walk("B", "C", 30))
            .addTransfer(walk("C", "G", 30)));

        RaptorSearchResult result = router.route(id("t", "A"), id("t", "H"), query, 4, 1.0);
        assertFalse(result.destinationReachable(), "B->C->G would be walk-to-walk");
        assertTrue(result.bestWalkLabel(index("C")).isPresent());
        assertTrue(result.bestWalkLabel(index("G")).isEmpty());
    }

    @Test
    void anExactDestinationMayBeReachedOnFootAfterARide() {
        RaptorRoundRouter router = router(graph().addTransfer(walk("B", "C", 60)));

        RaptorJourney journey = journey(router.route(id("t", "A"), id("t", "C"), query, 2, 1.0));
        assertEquals(1, journey.numberOfBoardings());
        assertEquals(mondayAt(8, 11, 0), journey.arrivalInstant());
        assertInstanceOf(RaptorWalkLeg.class, journey.legs().getLast());
    }

    @Test
    void accessAndEgressWalksAreTimedAndShownLeavingAsLateAsPossible() {
        RaptorRoundRouter router = router(graph());
        Footpath accessPath = Footpath.synthetic(120, FootpathSource.FIXTURE);
        Footpath egressPath = Footpath.synthetic(90, FootpathSource.FIXTURE);
        var request = new RaptorRequest(
            mondayAt(7, 50, 0),
            2,
            List.of(new RaptorAccess(index("A"), 120, accessPath)),
            List.of(new RaptorEgress(index("B"), 90, egressPath)),
            1.0,
            null,
            null
        );

        RaptorSearchResult result = router.route(request);
        RaptorJourney journey = journey(result);
        assertEquals(mondayAt(8, 11, 30), journey.arrivalInstant());
        RaptorWalkLeg access = assertInstanceOf(RaptorWalkLeg.class, journey.legs().getFirst());
        assertEquals(mondayAt(7, 58, 0), access.departureInstant(), "leave just in time for 08:00");
        assertEquals(mondayAt(8, 0, 0), access.arrivalInstant());
        assertEquals(mondayAt(7, 58, 0), journey.departureInstant());
        RaptorWalkLeg egress = assertInstanceOf(RaptorWalkLeg.class, journey.legs().getLast());
        assertEquals(RaptorWalkLeg.Kind.EGRESS, egress.kind());
        assertEquals(mondayAt(8, 10, 0), egress.departureInstant());
    }

    @Test
    void anEgressWalkCannotDirectlyFollowAnAccessWalk() {
        RaptorRoundRouter router = router(graph());
        Footpath path = Footpath.synthetic(60, FootpathSource.FIXTURE);
        var walkInWalkOut = new RaptorRequest(
            query,
            2,
            List.of(new RaptorAccess(index("A"), 60, path)),
            List.of(new RaptorEgress(index("A"), 60, path)),
            1.0,
            null,
            null
        );

        assertFalse(router.route(walkInWalkOut).destinationReachable());
    }

    @Test
    void rejectsATransferGraphForAnotherNetwork() {
        assertThrows(
            IllegalArgumentException.class,
            () -> new RaptorRoundRouter(network, RaptorTransferGraph.none(network.stops().size() + 1))
        );
    }

    private RaptorRoundRouter router(RaptorTransferGraph.Builder builder) {
        return new RaptorRoundRouter(network, builder.build());
    }

    private RaptorTransferGraph.Builder graph() {
        return RaptorTransferGraph.builder(network.stops().size());
    }

    private RaptorTransfer walk(String from, String to, double meters) {
        return new RaptorTransfer(index(from), index(to), Footpath.synthetic(meters, FootpathSource.FIXTURE));
    }

    private int index(String rawId) {
        return network.stopIndex(new FeedScopedId("t", rawId)).orElseThrow();
    }

    private static RaptorJourney journey(RaptorSearchResult result) {
        return new RaptorJourneyReconstructor().reconstruct(result).orElseThrow();
    }

    private static List<String> tripIds(RaptorJourney journey) {
        return journey.transitLegs().stream().map(leg -> leg.tripId().id()).toList();
    }
}
