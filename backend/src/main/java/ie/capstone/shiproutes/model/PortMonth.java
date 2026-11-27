package ie.capstone.shiproutes.model;

/**
 * One month at a port. Arrivals and stays come from port visits (null for a port without them);
 * vessels and hours from presence (null when that month was never downloaded). {@code aisDark}
 * marks months where AIS mostly stopped although the port kept working: show them as "no AIS",
 * not as zero traffic.
 */
public record PortMonth(
        String month,
        Integer arrivals,
        Integer cargoArrivals,
        Double medianStayDays,
        Integer uniqueVessels,
        Integer cargoVessels,
        Double vesselHours,
        boolean aisDark,
        boolean noData) {}
