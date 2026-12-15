package com.infinitestack.reports.catalog;

/**
 * Whether a Block can work here: UNSUPPORTED when it does not read the destination database, else what
 * the catalog has of the data it needs. Only AVAILABLE Blocks can be released and used.
 */
public enum AvailabilityStatus { AVAILABLE, STALE, MISSING_DATA, UNSUPPORTED }
