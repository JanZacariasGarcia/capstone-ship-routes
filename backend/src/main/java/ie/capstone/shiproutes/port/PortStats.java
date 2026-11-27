package ie.capstone.shiproutes.port;

import ie.capstone.shiproutes.model.PortMonth;
import ie.capstone.shiproutes.model.PortStay;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Monthly port statistics, computed the way {@code analyse_gfw.py} does, plus merged stays. */
public final class PortStats {

    static final int MIN_CONFIDENCE = 3;
    static final Duration MERGE_GAP = Duration.ofHours(24);
    /** A month is "no AIS" when its vessel-hours fall below this share of the recent normal level. */
    static final double DARK_SHARE = 0.02;
    /** The normal level must be at least this many vessel-hours a month for the rule to apply. */
    static final double DARK_MIN_BASELINE = 1000;
    static final int BASELINE_MONTHS = 24;
    static final int BASELINE_MIN_MONTHS = 6;

    private PortStats() {}

    /** Port-visit numbers per start month before merging, as in gfw_portvisits_month.csv. */
    public record RawMonth(int arrivals, int cargoArrivals, double medianStayHrs) {}

    public static Map<YearMonth, RawMonth> rawMonthly(List<PortVisit> visits) {
        Map<YearMonth, List<PortVisit>> by = new TreeMap<>();
        for (PortVisit v : visits) {
            if (v.confidence() >= MIN_CONFIDENCE) {
                by.computeIfAbsent(month(v.start()), m -> new ArrayList<>()).add(v);
            }
        }
        Map<YearMonth, RawMonth> out = new TreeMap<>();
        by.forEach((m, list) -> out.put(m, new RawMonth(
                list.size(),
                (int) list.stream().filter(v -> "cargo".equals(v.type())).count(),
                median(list.stream().mapToDouble(PortVisit::durationHrs).toArray()))));
        return out;
    }

    /** Confidence ≥ 3 visits, with each ship's visits less than 24 h apart merged into one stay. */
    public static List<PortStay> stays(List<PortVisit> visits) {
        Map<String, List<PortVisit>> byVessel = new HashMap<>();
        for (PortVisit v : visits) {
            if (v.confidence() >= MIN_CONFIDENCE && v.vesselId() != null) {
                byVessel.computeIfAbsent(v.vesselId(), k -> new ArrayList<>()).add(v);
            }
        }
        List<PortStay> out = new ArrayList<>();
        for (List<PortVisit> list : byVessel.values()) {
            list.sort(Comparator.comparing(PortVisit::start));
            PortVisit first = null;
            Instant end = null;
            int n = 0;
            for (PortVisit v : list) {
                if (first != null && Duration.between(end, v.start()).compareTo(MERGE_GAP) < 0) {
                    if (v.end().isAfter(end)) {
                        end = v.end();
                    }
                    n++;
                    continue;
                }
                if (first != null) {
                    out.add(stay(first, end, n));
                }
                first = v;
                end = v.end();
                n = 1;
            }
            if (first != null) {
                out.add(stay(first, end, n));
            }
        }
        out.sort(Comparator.comparing(PortStay::arrival));
        return out;
    }

    private static PortStay stay(PortVisit first, Instant end, int visits) {
        double hours = Duration.between(first.start(), end).toMinutes() / 60.0;
        return new PortStay(first.vesselId(), first.name(), first.flag(), first.type(), first.start(), end,
                Math.round(hours * 10) / 10.0, visits);
    }

    /**
     * One row per month from {@code from} to {@code to}. {@code presenceCovered} lists the months
     * whose presence was downloaded (missing ones are "no data", not zero).
     */
    public static List<PortMonth> monthly(
            boolean hasPortVisits,
            List<PortStay> stays,
            List<PresenceMonth> presence,
            Set<YearMonth> presenceCovered,
            YearMonth from,
            YearMonth to) {
        Map<YearMonth, List<PortStay>> staysBy = new HashMap<>();
        for (PortStay s : stays) {
            staysBy.computeIfAbsent(month(s.arrival()), m -> new ArrayList<>()).add(s);
        }
        Map<YearMonth, Set<String>> vessels = new HashMap<>();
        Map<YearMonth, Set<String>> cargo = new HashMap<>();
        Map<YearMonth, Double> hours = new HashMap<>();
        for (PresenceMonth p : presence) {
            vessels.computeIfAbsent(p.month(), m -> new HashSet<>()).add(p.vesselId());
            if ("CARGO".equalsIgnoreCase(p.type())) {
                cargo.computeIfAbsent(p.month(), m -> new HashSet<>()).add(p.vesselId());
            }
            hours.merge(p.month(), p.hours(), Double::sum);
        }

        List<PortMonth> out = new ArrayList<>();
        List<Double> normal = new ArrayList<>();
        for (YearMonth m = from; !m.isAfter(to); m = m.plusMonths(1)) {
            boolean covered = presenceCovered.contains(m);
            Double h = covered ? hours.getOrDefault(m, 0.0) : null;
            boolean dark = false;
            if (h != null) {
                List<Double> recent = normal.subList(Math.max(0, normal.size() - BASELINE_MONTHS), normal.size());
                if (recent.size() >= BASELINE_MIN_MONTHS) {
                    double base = median(recent.stream().mapToDouble(Double::doubleValue).toArray());
                    dark = base >= DARK_MIN_BASELINE && h < DARK_SHARE * base;
                }
                if (!dark) {
                    normal.add(h);
                }
            }
            List<PortStay> ms = staysBy.getOrDefault(m, List.of());
            out.add(new PortMonth(
                    m.toString(),
                    hasPortVisits ? ms.size() : null,
                    hasPortVisits ? (int) ms.stream().filter(s -> "cargo".equals(s.type())).count() : null,
                    hasPortVisits && !ms.isEmpty()
                            ? round2(median(ms.stream().mapToDouble(PortStay::hours).toArray()) / 24.0)
                            : null,
                    covered ? vessels.getOrDefault(m, Set.of()).size() : null,
                    covered ? cargo.getOrDefault(m, Set.of()).size() : null,
                    h == null ? null : (double) Math.round(h),
                    dark,
                    !covered));
        }
        return out;
    }

    /** Unique vessels by type per year, from stays. */
    public static Map<String, Map<String, Integer>> mixFromStays(List<PortStay> stays) {
        Map<String, Map<String, Set<String>>> by = new TreeMap<>();
        for (PortStay s : stays) {
            String year = Integer.toString(s.arrival().atZone(ZoneOffset.UTC).getYear());
            by.computeIfAbsent(year, y -> new TreeMap<>())
                    .computeIfAbsent(typeLabel(s.type()), t -> new HashSet<>()).add(s.vesselId());
        }
        return counts(by);
    }

    /** Unique vessels by type per year, from presence. */
    public static Map<String, Map<String, Integer>> mixFromPresence(List<PresenceMonth> presence) {
        Map<String, Map<String, Set<String>>> by = new TreeMap<>();
        for (PresenceMonth p : presence) {
            by.computeIfAbsent(Integer.toString(p.month().getYear()), y -> new TreeMap<>())
                    .computeIfAbsent(typeLabel(p.type()), t -> new HashSet<>()).add(p.vesselId());
        }
        return counts(by);
    }

    private static Map<String, Map<String, Integer>> counts(Map<String, Map<String, Set<String>>> by) {
        Map<String, Map<String, Integer>> out = new TreeMap<>();
        by.forEach((y, types) -> {
            Map<String, Integer> c = new TreeMap<>();
            types.forEach((t, ids) -> c.put(t, ids.size()));
            out.put(y, c);
        });
        return out;
    }

    static String typeLabel(String type) {
        if (type == null || type.isBlank() || type.equals("?")) {
            return "unknown";
        }
        return type.toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    static YearMonth month(Instant i) {
        return YearMonth.from(i.atZone(ZoneOffset.UTC));
    }

    static double median(double[] v) {
        if (v.length == 0) {
            return Double.NaN;
        }
        double[] s = v.clone();
        java.util.Arrays.sort(s);
        int n = s.length;
        return n % 2 == 1 ? s[n / 2] : (s[n / 2 - 1] + s[n / 2]) / 2.0;
    }

    static double round2(double v) {
        return Math.round(v * 100) / 100.0;
    }
}
