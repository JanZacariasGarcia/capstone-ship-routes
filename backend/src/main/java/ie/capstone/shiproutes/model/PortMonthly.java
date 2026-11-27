package ie.capstone.shiproutes.model;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * Monthly series for one port, 2012 to the latest data. {@code mixByYear} counts unique vessels
 * by type per year, from port calls (or from presence for a port without port visits).
 * {@code updating} is true while newer months are being fetched from GFW in the background.
 */
public record PortMonthly(
        PortSummary port,
        List<PortMonth> months,
        Map<String, Map<String, Integer>> mixByYear,
        String mixSource,
        LocalDate dataThrough,
        boolean updating,
        String updateError) {}
