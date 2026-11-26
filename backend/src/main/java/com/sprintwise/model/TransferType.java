package com.sprintwise.model;

import java.util.Arrays;
import java.util.Optional;

/** GTFS {@code transfers.txt} {@code transfer_type} values, preserved without parser types. */
public enum TransferType {
    /** 0 or blank: a recommended transfer point; no timing constraint is stated. */
    RECOMMENDED(0),
    /** 1: the departing vehicle is expected to wait for the arriving one. */
    TIMED(1),
    /** 2: a transfer that needs at least {@code min_transfer_time} seconds. */
    MINIMUM_TIME(2),
    /** 3: transfers are not possible between these stops or trips. */
    NOT_POSSIBLE(3),
    /** 4: in-seat transfer (rider stays aboard); not yet used by routing. */
    IN_SEAT(4),
    /** 5: in-seat transfer not allowed; not yet used by routing. */
    IN_SEAT_NOT_ALLOWED(5);

    private final int gtfsValue;

    TransferType(int gtfsValue) {
        this.gtfsValue = gtfsValue;
    }

    public int gtfsValue() {
        return gtfsValue;
    }

    public static Optional<TransferType> fromGtfsValue(int value) {
        return Arrays.stream(values()).filter(type -> type.gtfsValue == value).findFirst();
    }
}
