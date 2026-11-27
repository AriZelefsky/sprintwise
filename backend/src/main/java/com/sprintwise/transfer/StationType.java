package com.sprintwise.transfer;

/**
 * Station types for entry/exit time, one value per station end
 * (docs/STATION-ACCESS-ASSUMPTIONS.md). {@code distanceSeconds} is converted to an
 * equivalent walking distance at the reference speed (it scales with the rider's
 * speed and is sprintable); {@code fixedSeconds} never shrinks (fare gate,
 * elevators).
 */
public enum StationType {
    LIRR_OPEN_AIR(15, 0),
    LIRR_ELEVATED(45, 0),
    LIRR_UNDERGROUND_TERMINAL(60, 0),
    LIRR_PENN(120, 0),
    LIRR_VERY_DEEP(240, 0),
    SUBWAY_AT_GRADE(20, 10),
    SUBWAY_ELEVATED(35, 10),
    SUBWAY_UNDERGROUND(50, 10),
    SUBWAY_DEEP(120, 10),
    SUBWAY_DEEP_ELEVATOR(30, 100);

    private final int distanceSeconds;
    private final int fixedSeconds;

    StationType(int distanceSeconds, int fixedSeconds) {
        this.distanceSeconds = distanceSeconds;
        this.fixedSeconds = fixedSeconds;
    }

    public int distanceSeconds() {
        return distanceSeconds;
    }

    public int fixedSeconds() {
        return fixedSeconds;
    }

    /** The MTA open-data {@code Structure} value for a subway station. */
    public static StationType fromMtaStructure(String structure) {
        return switch (structure == null ? "" : structure.strip()) {
            case "Elevated", "Viaduct", "Embankment" -> SUBWAY_ELEVATED;
            case "At Grade", "Open Cut" -> SUBWAY_AT_GRADE;
            case "Subway" -> SUBWAY_UNDERGROUND;
            default -> throw new IllegalArgumentException("Unknown MTA station structure '" + structure + "'");
        };
    }
}
