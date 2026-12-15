package com.infinitestack.reports.catalog;

import java.util.List;

/** Whether a Block's data is in the catalog, requirement by requirement. */
public record BlockAvailability(String blockId, AvailabilityStatus status, String catalogOrigin,
                                String catalogError, List<RequirementCheck> checks) {

    /** The problem of a Block that reads only PostgreSQL, on an instance whose destination is Oracle. */
    static final String NO_ORACLE = "this block does not read Oracle yet";

    public static BlockAvailability unsupported(String blockId, CatalogSnapshot catalog) {
        return new BlockAvailability(blockId, AvailabilityStatus.UNSUPPORTED, catalog.origin(), null, List.of());
    }

    public List<String> problems() {
        if (status == AvailabilityStatus.UNSUPPORTED) return List.of(NO_ORACLE);
        List<String> all = new java.util.ArrayList<>();
        if (catalogError != null && status != AvailabilityStatus.AVAILABLE) all.add(catalogError);
        checks.forEach(c -> all.addAll(c.problems()));
        return all;
    }
}
