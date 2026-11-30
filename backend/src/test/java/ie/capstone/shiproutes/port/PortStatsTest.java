package ie.capstone.shiproutes.port;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ie.capstone.shiproutes.model.PortMonth;
import ie.capstone.shiproutes.model.PortStay;
import java.time.Instant;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PortStatsTest {

    static PortVisit visit(String vessel, String start, String end, int confidence, String type) {
        Instant a = Instant.parse(start);
        Instant b = Instant.parse(end);
        return new PortVisit(vessel + start, vessel, vessel.toUpperCase(), "PAN", type, a, b, confidence,
                (b.toEpochMilli() - a.toEpochMilli()) / 3_600_000.0);
    }

    @Test
    void mergesASingleShipsVisitsUnderADayApart() {
        // Port Sudan's overnight break-ups: three raw visits, two stays.
        List<PortVisit> v = List.of(
                visit("a", "2026-09-02T18:00:00Z", "2026-09-03T10:00:00Z", 4, "cargo"),
                visit("a", "2026-09-03T20:00:00Z", "2026-09-06T20:00:00Z", 3, "cargo"),
                visit("a", "2026-09-08T00:00:00Z", "2026-09-09T00:00:00Z", 4, "cargo"),
                visit("b", "2026-09-03T00:00:00Z", "2026-09-03T12:00:00Z", 4, "other_non_fishing"),
                visit("c", "2026-09-05T00:00:00Z", "2026-09-05T12:00:00Z", 2, "cargo"));
        List<PortStay> stays = PortStats.stays(v);
        assertEquals(3, stays.size());
        PortStay first = stays.get(0);
        assertEquals("a", first.vesselId());
        assertEquals(2, first.visits());
        assertEquals(98.0, first.hours());
        // Confidence 2 is dropped.
        assertTrue(stays.stream().noneMatch(s -> s.vesselId().equals("c")));
    }

    @Test
    void rawMonthsCountVisitsBeforeMerging() {
        List<PortVisit> v = List.of(
                visit("a", "2026-09-02T18:00:00Z", "2026-09-03T10:00:00Z", 4, "cargo"),
                visit("a", "2026-09-03T20:00:00Z", "2026-09-06T20:00:00Z", 3, "cargo"),
                visit("b", "2026-09-03T00:00:00Z", "2026-09-03T12:00:00Z", 4, "other_non_fishing"));
        PortStats.RawMonth m = PortStats.rawMonthly(v).get(YearMonth.of(2026, 9));
        assertEquals(3, m.arrivals());
        assertEquals(2, m.cargoArrivals());
        assertEquals(16.0, m.medianStayHrs());
    }

    static List<PresenceMonth> presence(YearMonth from, double[] hoursPerMonth) {
        List<PresenceMonth> out = new ArrayList<>();
        for (int i = 0; i < hoursPerMonth.length; i++) {
            out.add(new PresenceMonth("v" + i, from.plusMonths(i), "CARGO", hoursPerMonth[i], null));
        }
        return out;
    }

    @Test
    void flagsNoAisButNotARealCollapse() {
        YearMonth from = YearMonth.of(2021, 1);
        double[] h = new double[30];
        for (int i = 0; i < 14; i++) {
            h[i] = 60_000;          // normal traffic
        }
        for (int i = 14; i < 20; i++) {
            h[i] = 12_000;          // blockade: a real drop to 20%
        }
        for (int i = 20; i < 30; i++) {
            h[i] = 10;              // AIS goes dark
        }
        Set<YearMonth> covered = new HashSet<>();
        for (int i = 0; i < 30; i++) {
            covered.add(from.plusMonths(i));
        }
        List<PortMonth> m = PortStats.monthly(true, List.of(), presence(from, h), covered, from, from.plusMonths(29));
        assertFalse(m.get(15).aisDark(), "a drop to 20% is real traffic");
        assertTrue(m.get(20).aisDark(), "under 2% of normal is AIS going dark");
        assertTrue(m.get(29).aisDark(), "stays dark: dark months never become the new normal");
    }

    @Test
    void missingDownloadsAreNoDataNotZero() {
        YearMonth from = YearMonth.of(2016, 1);
        Set<YearMonth> covered = Set.of(from);
        List<PortMonth> m = PortStats.monthly(true, List.of(), presence(from, new double[] {500}), covered, from, from.plusMonths(1));
        assertFalse(m.get(0).noData());
        assertEquals(1, m.get(0).uniqueVessels());
        assertTrue(m.get(1).noData());
        assertNull(m.get(1).uniqueVessels());
        assertEquals(0, m.get(1).arrivals());
    }

    @Test
    void presenceOnlyPortsHaveNoArrivals() {
        YearMonth from = YearMonth.of(2020, 8);
        List<PortMonth> m = PortStats.monthly(false, List.of(), presence(from, new double[] {5}), Set.of(from), from, from);
        assertNull(m.get(0).arrivals());
        assertNull(m.get(0).medianStayDays());
        assertEquals(1, m.get(0).uniqueVessels());
    }

    @Test
    void chartsStopAtTheLastWholeMonth() {
        // On the last day of November, GFW is still five days behind: November is not whole yet.
        java.time.LocalDate through = java.time.LocalDate.of(2026, 11, 30).minusDays(PortService.GFW_LAG_DAYS);
        assertEquals(YearMonth.of(2026, 10), PortService.lastCompleteMonth(through));
        assertEquals(YearMonth.of(2026, 10), PortService.lastCompleteMonth(java.time.LocalDate.of(2026, 10, 31)));
    }

    @Test
    void vesselMixCountsShipsOncePerYear() {
        List<PortStay> stays = PortStats.stays(List.of(
                visit("a", "2026-01-02T00:00:00Z", "2026-01-03T00:00:00Z", 4, "cargo"),
                visit("a", "2026-03-02T00:00:00Z", "2026-03-03T00:00:00Z", 4, "cargo"),
                visit("b", "2026-03-02T00:00:00Z", "2026-03-03T00:00:00Z", 4, "other_non_fishing")));
        var mix = PortStats.mixFromStays(stays).get("2026");
        assertEquals(1, mix.get("cargo"));
        assertEquals(1, mix.get("other non fishing"));
    }
}
