package ie.capstone.shiproutes.model;

/** One GFW vessel identity (a ship can have several, e.g. after a re-flag). */
public record VesselSummary(
        String id,
        String name,
        String flag,
        String type,
        String imo,
        String mmsi,
        String callsign,
        Double lengthM,
        String firstSeen,
        String lastSeen) {}
