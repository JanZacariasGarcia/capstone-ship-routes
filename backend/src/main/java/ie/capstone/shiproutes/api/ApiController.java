package ie.capstone.shiproutes.api;

import ie.capstone.shiproutes.config.AppProperties;
import ie.capstone.shiproutes.gfw.GfwException;
import ie.capstone.shiproutes.model.RouteJobView;
import ie.capstone.shiproutes.model.RouteRequest;
import ie.capstone.shiproutes.model.VesselSummary;
import ie.capstone.shiproutes.route.RouteJobService;
import ie.capstone.shiproutes.route.VesselService;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class ApiController {

    static final LocalDate FIRST_DAY = LocalDate.of(2012, 1, 1);
    static final Set<Double> ACCURACIES = Set.of(10.0, 5.0, 2.5, 1.25);

    private final VesselService vessels;
    private final RouteJobService routes;
    private final int maxDays;

    public ApiController(VesselService vessels, RouteJobService routes, AppProperties props) {
        this.vessels = vessels;
        this.routes = routes;
        this.maxDays = props.route() == null || props.route().maxDays() < 1 ? 400 : props.route().maxDays();
    }

    /** For wake-up checks once the API runs on Render. */
    @GetMapping(value = "/health", produces = MediaType.TEXT_PLAIN_VALUE)
    public String health() {
        return "ok";
    }

    @GetMapping("/vessels/search")
    public List<VesselSummary> search(@RequestParam("q") String q) {
        return vessels.search(q);
    }

    @GetMapping("/vessels/{id}")
    public ResponseEntity<VesselSummary> vessel(@PathVariable String id) {
        return vessels.get(id).map(ResponseEntity::ok).orElse(ResponseEntity.notFound().build());
    }

    @PostMapping("/routes")
    public ResponseEntity<RouteJobView> startRoute(@RequestBody RouteRequest req) {
        if (req == null || req.vesselId() == null || req.vesselId().isBlank() || !req.vesselId().matches("[A-Za-z0-9-]+")) {
            throw new BadRequest("vesselId is required");
        }
        if (req.from() == null || req.to() == null) {
            throw new BadRequest("from and to are required (YYYY-MM-DD)");
        }
        LocalDate today = LocalDate.now();
        if (req.from().isAfter(req.to())) {
            throw new BadRequest("from must be on or before to");
        }
        if (req.from().isBefore(FIRST_DAY) || req.to().isAfter(today)) {
            throw new BadRequest("Dates must be between 2012-01-01 and today");
        }
        long days = ChronoUnit.DAYS.between(req.from(), req.to()) + 1;
        if (days > maxDays) {
            throw new BadRequest("The range is " + days + " days; the limit is " + maxDays);
        }
        double accuracy = req.accuracyDeg() == null ? 10.0 : req.accuracyDeg();
        if (!ACCURACIES.contains(accuracy)) {
            throw new BadRequest("accuracyDeg must be 10, 5, 2.5 or 1.25");
        }
        RouteJobView job = routes.start(req.vesselId(), req.from(), req.to(), accuracy);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(job);
    }

    @GetMapping("/routes/{jobId}")
    public ResponseEntity<RouteJobView> route(@PathVariable String jobId) {
        return routes.get(jobId).map(ResponseEntity::ok).orElse(ResponseEntity.notFound().build());
    }

    static class BadRequest extends RuntimeException {
        BadRequest(String message) {
            super(message);
        }
    }

    @ExceptionHandler(BadRequest.class)
    ResponseEntity<Map<String, String>> badRequest(BadRequest e) {
        return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(GfwException.class)
    ResponseEntity<Map<String, String>> gfw(GfwException e) {
        HttpStatus status = switch (e.status()) {
            case 404 -> HttpStatus.NOT_FOUND;
            case 429 -> HttpStatus.TOO_MANY_REQUESTS;
            default -> HttpStatus.BAD_GATEWAY;
        };
        return ResponseEntity.status(status).body(Map.of("error", e.getMessage()));
    }
}
