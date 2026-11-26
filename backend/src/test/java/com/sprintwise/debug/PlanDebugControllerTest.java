package com.sprintwise.debug;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/** HTTP contract of {@code POST /debug/plan} with street walking disabled. */
@SpringBootTest
@AutoConfigureMockMvc
class PlanDebugControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws Exception {
        Path fixture = Path.of(PlanDebugControllerTest.class.getClassLoader()
            .getResource("fixtures/synthetic-gtfs").toURI());
        registry.add("sprintwise.walking.enabled", () -> "false");
        registry.add("sprintwise.gtfs.feeds[0].id", () -> "syn");
        registry.add("sprintwise.gtfs.feeds[0].path", fixture::toString);
        registry.add("sprintwise.gtfs.feeds[0].enabled", () -> "true");
        registry.add("sprintwise.gtfs.feeds[1].id", () -> "unused");
        registry.add("sprintwise.gtfs.feeds[1].enabled", () -> "false");
    }

    @Test
    void plansBetweenStopsAndExpandsAParentStation() throws Exception {
        mockMvc.perform(plan("""
                {"from":{"stopId":"syn:B_STATION"},"to":{"stopId":"syn:C"},
                 "departAt":"2026-08-12T08:04:00-04:00","walkSpeedMetersPerSecond":1.0}
                """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.reachable").value(true))
            .andExpect(jsonPath("$.arrivalAt").value("2026-08-12T12:15:50Z"))
            .andExpect(jsonPath("$.numberOfBoardedTrips").value(1))
            .andExpect(jsonPath("$.legs[0].mode").value("TRANSIT"))
            .andExpect(jsonPath("$.legs[0].tripId").value("syn:BLUE_EARLY"))
            .andExpect(jsonPath("$.legs[0].boardingStopName").value("Beta Blue Platform"))
            .andExpect(jsonPath("$.diagnostics.accessStopCount").value(2));
    }

    @Test
    void coordinatesNeedStreetWalking() throws Exception {
        mockMvc.perform(plan("""
                {"from":{"lat":39.999,"lon":-74.0},"to":{"stopId":"syn:C"},
                 "departAt":"2026-08-12T08:04:00-04:00"}
                """))
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.code").value("walking_unavailable"));
    }

    @Test
    void rejectsMalformedPlacesAndSpeeds() throws Exception {
        mockMvc.perform(plan("""
                {"from":{"stopId":"syn:A","lat":40.0,"lon":-74.0},"to":{"stopId":"syn:C"},
                 "departAt":"2026-08-12T08:04:00-04:00"}
                """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("invalid_place"));
        mockMvc.perform(plan("""
                {"from":{"lat":95.0,"lon":-74.0},"to":{"stopId":"syn:C"},
                 "departAt":"2026-08-12T08:04:00-04:00"}
                """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("invalid_place"));
        mockMvc.perform(plan("""
                {"from":{"stopId":"syn:A"},"to":{"stopId":"syn:C"},
                 "departAt":"2026-08-12T08:04:00-04:00","walkSpeedMetersPerSecond":9}
                """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("invalid_walk_speed"));
        mockMvc.perform(plan("""
                {"from":{"stopId":"syn:NOWHERE"},"to":{"stopId":"syn:C"},
                 "departAt":"2026-08-12T08:04:00-04:00"}
                """))
            .andExpect(status().isNotFound());
    }

    private static org.springframework.test.web.servlet.RequestBuilder plan(String body) {
        return post("/debug/plan").contentType(MediaType.APPLICATION_JSON).content(body);
    }
}
