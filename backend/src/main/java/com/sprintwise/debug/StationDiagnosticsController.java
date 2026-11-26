package com.sprintwise.debug;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.sprintwise.diagnostics.StationSnapReport;
import com.sprintwise.walking.WalkingUnavailableException;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Read-only station diagnostics computed once at startup (ROUTING-PLAN Phase 4.2). */
@RestController
@RequestMapping("/debug/stations")
public final class StationDiagnosticsController {

    private final StationSnapReport report;

    public StationDiagnosticsController(StationSnapReport report) {
        this.report = report;
    }

    /**
     * Stations whose coordinate is far from the walkable street graph, worst first.
     * {@code all=true} lists every station instead of only those beyond the threshold.
     */
    @GetMapping("/snap-report")
    public SnapReportResponse snapReport(@RequestParam(defaultValue = "false") boolean all) {
        if (!report.isAvailable()) {
            throw new WalkingUnavailableException(
                "the station snap report needs the GraphHopper foot graph ("
                    + report.unavailableReason().orElse("unavailable") + ")"
            );
        }
        List<StationSnapReport.Entry> listed = all ? report.entries() : report.flagged();
        return new SnapReportResponse(
            report.thresholdMeters(),
            report.entries().size(),
            report.flagged().size(),
            report.unsnappableCount(),
            Math.round(report.percentileMeters(50) * 10) / 10.0,
            Math.round(report.percentileMeters(95) * 10) / 10.0,
            listed.stream().map(StationResponse::from).toList()
        );
    }

    public record SnapReportResponse(
        double thresholdMeters,
        int stationCount,
        int flaggedCount,
        long unsnappableCount,
        double medianSnapMeters,
        double p95SnapMeters,
        List<StationResponse> stations
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record StationResponse(
        String stationId,
        String name,
        double latitude,
        double longitude,
        Double snapMeters,
        boolean unsnappable,
        int servedStopCount
    ) {
        static StationResponse from(StationSnapReport.Entry entry) {
            return new StationResponse(
                entry.stationId().toString(),
                entry.name(),
                entry.latitude(),
                entry.longitude(),
                entry.unsnappable() ? null : Math.round(entry.snapMeters() * 10) / 10.0,
                entry.unsnappable(),
                entry.servedStopCount()
            );
        }
    }
}
