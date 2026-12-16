package com.infinitestack.reports.blocks.sathub.imagery;

import java.io.IOException;
import java.time.LocalDate;
import java.util.List;

/** Finds Sentinel-2 L2A scenes over an area, newest first. */
public interface SceneSearch {

    /**
     * @param bboxLonLat {minLon, minLat, maxLon, maxLat}
     * @param since      only scenes acquired on or after this date
     * @param until      only scenes acquired on or before this date (UTC); null = up to now
     * @param maxCloud   scene cloud cover, percent (eo:cloud_cover)
     */
    List<SceneItem> search(double[] bboxLonLat, LocalDate since, LocalDate until, double maxCloud, int limit) throws IOException;
}
