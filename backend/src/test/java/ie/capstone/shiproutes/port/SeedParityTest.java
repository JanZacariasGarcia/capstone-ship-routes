package ie.capstone.shiproutes.port;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * Checks the Java parser against the Python analysis: before merging, monthly port-visit numbers
 * must equal gfw_portvisits_month.csv, and presence numbers gfw_area_month_panel.csv. Runs only
 * when GFW_DATA_DIR points at Data/GFW_test/output (the CSVs sit one folder up).
 */
class SeedParityTest {

    static Path dataDir() {
        String d = System.getenv("GFW_DATA_DIR");
        return d == null || d.isBlank() ? null : Path.of(d);
    }

    static List<String[]> csv(Path file) throws Exception {
        List<String[]> rows = new ArrayList<>();
        List<String> lines = Files.readAllLines(file);
        for (int i = 1; i < lines.size(); i++) {
            rows.add(lines.get(i).split(",", -1));
        }
        return rows;
    }

    @Test
    void portVisitMonthsMatchThePythonCsv() throws Exception {
        Path dir = dataDir();
        assumeTrue(dir != null && Files.isDirectory(dir), "GFW_DATA_DIR not set");
        Path file = dir.getParent().resolve("gfw_portvisits_month.csv");
        assumeTrue(Files.isRegularFile(file), "gfw_portvisits_month.csv not found");
        SeedLoader loader = new SeedLoader(JsonMapper.builder().build());

        Map<String, Map<YearMonth, PortStats.RawMonth>> ours = new HashMap<>();
        for (String port : List.of("odesa", "hodeidah", "port_sudan")) {
            ours.put(port, PortStats.rawMonthly(loader.visits(dir, port)));
        }
        int checked = 0;
        Map<String, Integer> rowsPerPort = new HashMap<>();
        for (String[] r : csv(file)) {
            String port = r[0];
            if (!ours.containsKey(port)) {
                continue;
            }
            YearMonth m = YearMonth.parse(r[1].substring(0, 7));
            PortStats.RawMonth j = ours.get(port).get(m);
            assertTrue(j != null, port + " " + m + " missing in Java");
            assertEquals(Integer.parseInt(r[2]), j.arrivals(), port + " " + m + " arrivals");
            assertEquals(Integer.parseInt(r[3]), j.cargoArrivals(), port + " " + m + " cargo arrivals");
            assertEquals(Double.parseDouble(r[4]), j.medianStayHrs(), 1e-6, port + " " + m + " median stay");
            rowsPerPort.merge(port, 1, Integer::sum);
            checked++;
        }
        // Every Java month is in the CSV too.
        for (var e : ours.entrySet()) {
            assertEquals(rowsPerPort.getOrDefault(e.getKey(), 0), e.getValue().size(), e.getKey() + " month count");
        }
        System.out.println("Port-visit months checked against gfw_portvisits_month.csv: " + checked + " " + rowsPerPort);
        assertTrue(checked > 400);
    }

    @Test
    void presenceMonthsMatchThePythonPanel() throws Exception {
        Path dir = dataDir();
        assumeTrue(dir != null && Files.isDirectory(dir), "GFW_DATA_DIR not set");
        Path file = dir.getParent().resolve("gfw_area_month_panel.csv");
        assumeTrue(Files.isRegularFile(file), "gfw_area_month_panel.csv not found");
        SeedLoader loader = new SeedLoader(JsonMapper.builder().build());
        int checked = 0;
        for (String port : List.of("odesa", "hodeidah", "port_sudan", "mocimboa")) {
            List<PresenceMonth> rows = loader.presence(dir, port).rows();
            Map<YearMonth, Set<String>> vessels = new HashMap<>();
            Map<YearMonth, Set<String>> cargo = new HashMap<>();
            Map<YearMonth, Double> hours = new HashMap<>();
            for (PresenceMonth p : rows) {
                vessels.computeIfAbsent(p.month(), k -> new HashSet<>()).add(p.vesselId());
                if ("CARGO".equalsIgnoreCase(p.type())) {
                    cargo.computeIfAbsent(p.month(), k -> new HashSet<>()).add(p.vesselId());
                }
                hours.merge(p.month(), p.hours(), Double::sum);
            }
            for (String[] r : csv(file)) {
                if (!r[0].equals(port) || r[2].isEmpty()) {
                    continue; // empty = month never downloaded
                }
                YearMonth m = YearMonth.parse(r[1].substring(0, 7));
                assertEquals((int) Double.parseDouble(r[2]), vessels.getOrDefault(m, Set.of()).size(), port + " " + m + " vessels");
                assertEquals(Double.parseDouble(r[3]), hours.getOrDefault(m, 0.0), 1e-6, port + " " + m + " hours");
                assertEquals((int) Double.parseDouble(r[4]), cargo.getOrDefault(m, Set.of()).size(), port + " " + m + " cargo vessels");
                checked++;
            }
        }
        System.out.println("Presence months checked against gfw_area_month_panel.csv: " + checked);
        assertTrue(checked > 500);
    }
}
