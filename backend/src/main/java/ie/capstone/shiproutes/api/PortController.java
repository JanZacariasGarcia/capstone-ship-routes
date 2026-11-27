package ie.capstone.shiproutes.api;

import ie.capstone.shiproutes.model.PortMonthly;
import ie.capstone.shiproutes.model.PortStay;
import ie.capstone.shiproutes.model.PortSummary;
import ie.capstone.shiproutes.port.PortService;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ports")
public class PortController {

    static final int MAX_CALL_DAYS = 400;

    private final PortService ports;

    public PortController(PortService ports) {
        this.ports = ports;
    }

    @GetMapping
    public List<PortSummary> list() {
        return ports.ports();
    }

    @GetMapping("/{id}/monthly")
    public ResponseEntity<PortMonthly> monthly(@PathVariable String id) {
        return ports.monthly(id).map(ResponseEntity::ok).orElse(ResponseEntity.notFound().build());
    }

    @GetMapping("/{id}/calls")
    public ResponseEntity<?> calls(
            @PathVariable String id,
            @RequestParam("from") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam("to") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        if (from.isAfter(to)) {
            return ResponseEntity.badRequest().body(Map.of("error", "from must be on or before to"));
        }
        if (ChronoUnit.DAYS.between(from, to) > MAX_CALL_DAYS) {
            return ResponseEntity.badRequest().body(Map.of("error", "The range is limited to " + MAX_CALL_DAYS + " days"));
        }
        return ports.calls(id, from, to).<ResponseEntity<?>>map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    @ExceptionHandler(PortService.SeedMissing.class)
    ResponseEntity<Map<String, String>> seedMissing(PortService.SeedMissing e) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error", e.getMessage()));
    }
}
