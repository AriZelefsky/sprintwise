package com.sprintwise.debug;

import static com.sprintwise.testing.TestFeed.seconds;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sprintwise.diagnostics.StationSnapReport;
import com.sprintwise.raptor.RaptorNetwork;
import com.sprintwise.testing.TestFeed;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class StationDiagnosticsControllerTest {

    private final RaptorNetwork network = TestFeed.network(TestFeed.feed("mta")
        .stop("NEAR", 40.1, -74.0)
        .stop("FAR", 40.2, -74.0)
        .trip("T", "NEAR", seconds(8, 0), "FAR", seconds(8, 5))
        .build());

    @Test
    void listsFlaggedStationsWorstFirstOrEveryStationOnRequest() throws Exception {
        StationSnapReport report = StationSnapReport.measure(
            network,
            point -> point.latitude() > 40.15 ? 75.25 : 4.0,
            50
        );
        MockMvc mvc = mvc(report);

        mvc.perform(get("/debug/stations/snap-report"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.thresholdMeters").value(50.0))
            .andExpect(jsonPath("$.stationCount").value(2))
            .andExpect(jsonPath("$.flaggedCount").value(1))
            .andExpect(jsonPath("$.stations", hasSize(1)))
            .andExpect(jsonPath("$.stations[0].stationId").value("mta:FAR"))
            .andExpect(jsonPath("$.stations[0].snapMeters").value(75.3))
            .andExpect(jsonPath("$.stations[0].unsnappable").value(false));
        mvc.perform(get("/debug/stations/snap-report").param("all", "true"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.stations", hasSize(2)))
            .andExpect(jsonPath("$.stations[1].stationId").value("mta:NEAR"));
    }

    @Test
    void reportsServiceUnavailableWithoutAStreetGraph() throws Exception {
        mvc(StationSnapReport.unavailable("disabled by sprintwise.walking.enabled=false"))
            .perform(get("/debug/stations/snap-report"))
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.code").value("walking_unavailable"));
    }

    private static MockMvc mvc(StationSnapReport report) {
        return MockMvcBuilders.standaloneSetup(new StationDiagnosticsController(report))
            .setControllerAdvice(new DebugApiExceptionHandler())
            .build();
    }
}
