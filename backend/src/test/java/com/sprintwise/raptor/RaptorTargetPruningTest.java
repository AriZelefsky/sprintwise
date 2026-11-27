package com.sprintwise.raptor;

import static com.sprintwise.testing.TestFeed.mondayAt;
import static com.sprintwise.testing.TestFeed.seconds;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sprintwise.model.FeedScopedId;
import com.sprintwise.testing.TestFeed;
import com.sprintwise.walking.Footpath;
import com.sprintwise.walking.FootpathSource;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Target pruning (ROUTING-PLAN 4.5) must never change the answer. The risky case
 * is a tie: a later-round route that reaches the destination at exactly the best
 * time so far. Pruning drops it; without pruning it is found but loses the tie to
 * the earlier round (fewer boardings). Either way the answer is the same.
 */
class RaptorTargetPruningTest {

    /*
     * DIRECT: A 08:00 -> D 09:00, then a 60 s walk: at the door 09:01        (round 1)
     * FEEDER: A 08:00 -> B 08:10, LINK: B 08:20 -> Z 09:01, Z is the door   (round 2: a tie)
     * FAST_LINK: B 08:30 -> Y 08:50, Y is the door                          (round 2: strictly earlier)
     */
    private final RaptorNetwork network = TestFeed.network(TestFeed.feed("t")
        .trip("DIRECT", "A", seconds(8, 0), "D", seconds(9, 0))
        .trip("FEEDER", "A", seconds(8, 0), "B", seconds(8, 10))
        .trip("LINK", "B", seconds(8, 20), "Z", seconds(9, 0) + 60)
        .trip("FAST_LINK", "B", seconds(8, 30), "Y", seconds(8, 50))
        .build());

    private final RaptorTransferGraph noTransfers = RaptorTransferGraph.none(network.stops().size());
    private final RaptorRoundRouter pruned = new RaptorRoundRouter(network, noTransfers, true);
    private final RaptorRoundRouter unpruned = new RaptorRoundRouter(network, noTransfers, false);

    @Test
    void aLaterRoundTieIsPrunedButTheAnswerIsTheSame() {
        RaptorRequest request = request("D", "Z");

        RaptorSearchResult withPruning = pruned.route(request);
        RaptorSearchResult withoutPruning = unpruned.route(request);

        assertTrue(withoutPruning.bestRideLabel(index("Z")).isPresent(), "unpruned search finds the tying route");
        assertFalse(withPruning.bestRideLabel(index("Z")).isPresent(), "pruned search never creates it");

        RaptorJourney a = journey(withPruning);
        RaptorJourney b = journey(withoutPruning);
        assertEquals(List.of("DIRECT"), tripIds(a), "the tie goes to the earlier round (fewer boardings)");
        assertEquals(tripIds(a), tripIds(b));
        assertEquals(a.arrivalInstant(), b.arrivalInstant());
        assertEquals(mondayAt(9, 1, 0), a.arrivalInstant());
    }

    @Test
    void aStrictlyEarlierLaterRoundRouteIsStillFound() {
        RaptorRequest request = request("D", "Y");

        RaptorJourney a = journey(pruned.route(request));
        RaptorJourney b = journey(unpruned.route(request));
        assertEquals(List.of("FEEDER", "FAST_LINK"), tripIds(a));
        assertEquals(tripIds(a), tripIds(b));
        assertEquals(mondayAt(8, 50, 0), a.arrivalInstant());
    }

    /** Start at A; the door is a 60 s walk from {@code walkFrom} and right at {@code atDoor}. */
    private RaptorRequest request(String walkFrom, String atDoor) {
        Footpath path = Footpath.synthetic(60, FootpathSource.FIXTURE);
        return new RaptorRequest(
            mondayAt(7, 59, 0),
            3,
            List.of(RaptorAccess.atStop(index("A"))),
            List.of(new RaptorEgress(index(walkFrom), 60, path), RaptorEgress.atStop(index(atDoor))),
            1.0,
            null,
            null
        );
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
