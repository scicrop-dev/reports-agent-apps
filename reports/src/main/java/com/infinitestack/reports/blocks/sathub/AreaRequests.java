package com.infinitestack.reports.blocks.sathub;

import java.io.IOException;
import java.time.LocalDate;

/** Asks Satellite Hub to register an area and compute its indices; asking again for the same area only returns its state. */
public interface AreaRequests {

    /** @param status QUEUED, CATALOG, ANALYTICS, DONE or FAILED; error: why it failed */
    record Answer(String status, String from, String to, String error) {}

    Answer request(Object geometry, String name, LocalDate from, LocalDate to) throws IOException, Refused;

    /** Satellite Hub cannot take the request, and asking again will not help. The message is for the reader of the report. */
    class Refused extends Exception {
        public Refused(String message) {
            super(message);
        }
    }
}
