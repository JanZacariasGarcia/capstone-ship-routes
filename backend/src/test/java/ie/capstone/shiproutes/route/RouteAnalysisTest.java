package ie.capstone.shiproutes.route;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ie.capstone.shiproutes.model.Leg;
import ie.capstone.shiproutes.model.PortCall;
import ie.capstone.shiproutes.model.RoutePoint;
import ie.capstone.shiproutes.model.Voyage;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class RouteAnalysisTest {

    static final JsonMapper JSON = JsonMapper.builder().build();

    static JsonNode visit(String start, String end, String id, String name, String flag, double lat, double lon, int confidence) {
        String anchorage = "{\"id\":\"" + id + "\",\"flag\":\"" + flag + "\",\"lat\":" + lat + ",\"lon\":" + lon
                + (name == null ? "" : ",\"name\":\"" + name + "\"") + "}";
        return JSON.readTree("{\"start\":\"" + start + "\",\"end\":\"" + end + "\",\"position\":{\"lat\":" + lat
                + ",\"lon\":" + lon + "},\"port_visit\":{\"confidence\":\"" + confidence + "\",\"startAnchorage\":"
                + anchorage + "}}");
    }

    @Test
    void mergesSamePortVisitsUnderADayApart() {
        List<JsonNode> v = List.of(
                visit("2026-09-02T17:54:00Z", "2026-09-03T10:00:00Z", "sdn-portsudan", "PORT SUDAN", "SDN", 19.61, 37.27, 4),
                visit("2026-09-03T20:00:00Z", "2026-09-06T20:52:00Z", "sdn-portsudan", null, "SDN", 19.62, 37.28, 3),
                visit("2026-09-08T00:00:00Z", "2026-09-09T05:00:00Z", "sdn-portsudan", null, "SDN", 19.62, 37.28, 4));
        List<PortCall> calls = RouteAnalysis.portCalls(v);
        assertEquals(2, calls.size());
        assertEquals(2, calls.get(0).visits());
        assertEquals("2026-09-06T20:52:00Z", calls.get(0).departure().toString());
        // The third visit has no name: it takes the name another visit gave the same anchorage.
        assertEquals("PORT SUDAN", calls.get(1).port());
    }

    @Test
    void dropsLowConfidenceVisitsAndNamesFromIds() {
        List<JsonNode> v = List.of(
                visit("2026-09-02T00:00:00Z", "2026-09-02T05:00:00Z", "sau-jeddah", null, "SAU", 21.46, 39.08, 2),
                visit("2026-09-04T00:00:00Z", "2026-09-04T05:00:00Z", "sau-jeddah", null, "SAU", 21.46, 39.08, 3));
        List<PortCall> calls = RouteAnalysis.portCalls(v);
        assertEquals(1, calls.size());
        assertEquals("JEDDAH", calls.get(0).port());
    }

    @Test
    void keepsDifferentPortsApartEvenWhenClose() {
        List<JsonNode> v = List.of(
                visit("2023-08-26T01:42:00Z", "2023-08-28T21:49:00Z", "nld-rotterdam", "ROTTERDAM", "NLD", 51.98, 4.0, 4),
                visit("2023-08-29T07:05:00Z", "2023-08-29T23:03:00Z", "gbr-felixstowe", "FELIXSTOWE", "GBR", 51.89, 1.69, 4));
        assertEquals(2, RouteAnalysis.portCalls(v).size());
    }

    static List<PortCall> asiaEurope(boolean viaEgypt) {
        List<JsonNode> v = new ArrayList<>();
        v.add(visit("2023-08-04T02:20:00Z", "2023-08-05T06:59:00Z", "mys-telokramunia", "TELOK RAMUNIA", "MYS", 1.38, 104.36, 4));
        if (viaEgypt) {
            v.add(visit("2023-08-16T17:31:00Z", "2023-08-17T05:45:00Z", "egy-suez", "SUEZ SOUTH ANCHORAGE", "EGY", 29.70, 32.59, 4));
        }
        v.add(visit("2023-08-26T01:42:00Z", "2023-08-28T21:49:00Z", "nld-rotterdam", "ROTTERDAM MAASVLAKTE", "NLD", 51.98, 4.0, 4));
        return RouteAnalysis.portCalls(v);
    }

    static RoutePoint point(String date, double lon, double lat) {
        return new RoutePoint(LocalDate.parse(date), lon, lat, 24, 18, 10, List.of());
    }

    @Test
    void tagsSuezWhenTheShipCallsInEgypt() {
        List<Voyage> v = RouteAnalysis.voyages(asiaEurope(true), List.of());
        assertEquals(1, v.size());
        assertEquals("SUEZ", v.get(0).via());
        assertEquals("Asia → Europe", v.get(0).direction());
        assertEquals(List.of("SUEZ SOUTH ANCHORAGE"), v.get(0).callsBetween());
        assertEquals(20.8, v.get(0).days());
    }

    @Test
    void tagsCapeFromPositionsOffSouthernAfrica() {
        List<RoutePoint> pts = List.of(point("2023-08-12", 55, -30), point("2023-08-15", 25, -40), point("2023-08-22", -5, 40));
        assertEquals("CAPE", RouteAnalysis.voyages(asiaEurope(false), pts).get(0).via());
    }

    @Test
    void tagsSuezFromPositionsInTheRedSea() {
        List<RoutePoint> pts = List.of(point("2023-08-14", 35, 20), point("2023-08-20", 15, 40));
        assertEquals("SUEZ", RouteAnalysis.voyages(asiaEurope(false), pts).get(0).via());
    }

    @Test
    void leavesTheRouteUnknownWithoutEvidence() {
        Voyage v = RouteAnalysis.voyages(asiaEurope(false), List.of()).get(0);
        assertEquals("UNKNOWN", v.via());
        assertTrue(v.viaReason().contains("No positions"));
    }

    @Test
    void legsJoinConsecutiveCalls() {
        List<Leg> legs = RouteAnalysis.legs(asiaEurope(true));
        assertEquals(2, legs.size());
        assertEquals(11.4, legs.get(0).days());
        assertEquals(8.8, legs.get(1).days());
    }
}
