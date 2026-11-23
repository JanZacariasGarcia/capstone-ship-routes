package ie.capstone.shiproutes.model;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** A ship's route between two dates, as served to the site. */
public record Route(
        String vesselId,
        String vesselName,
        LocalDate from,
        LocalDate to,
        double accuracyDeg,
        String method,
        List<RoutePoint> points,
        List<LocalDate> missingDays,
        List<PortCall> portCalls,
        List<AisGap> gaps,
        List<Loitering> loitering,
        List<Leg> legs,
        List<Voyage> voyages,
        RouteStats stats,
        Instant builtAt) {}
