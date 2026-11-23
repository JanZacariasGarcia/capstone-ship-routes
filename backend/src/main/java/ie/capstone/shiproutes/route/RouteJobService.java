package ie.capstone.shiproutes.route;

import ie.capstone.shiproutes.cache.Cache;
import ie.capstone.shiproutes.config.AppProperties;
import ie.capstone.shiproutes.gfw.GfwException;
import ie.capstone.shiproutes.model.Route;
import ie.capstone.shiproutes.model.RouteJobView;
import ie.capstone.shiproutes.model.RouteProgress;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * Builds routes as background jobs (they take minutes) and caches finished routes, so asking
 * for the same route again makes no GFW calls.
 */
@Service
public class RouteJobService {

    private static final Logger log = LoggerFactory.getLogger(RouteJobService.class);
    static final String NAMESPACE = "routes";

    private final RouteBuilder builder;
    private final Cache cache;
    private final ObjectMapper json;
    private final ExecutorService pool;
    private final Map<String, Job> jobs = new ConcurrentHashMap<>();
    private final Map<String, String> activeByKey = new ConcurrentHashMap<>();

    public RouteJobService(RouteBuilder builder, Cache cache, ObjectMapper json, AppProperties props) {
        this.builder = builder;
        this.cache = cache;
        this.json = json;
        int workers = props.route() == null || props.route().workers() < 1 ? 2 : props.route().workers();
        this.pool = Executors.newFixedThreadPool(workers, r -> {
            Thread t = new Thread(r, "route-builder");
            t.setDaemon(true);
            return t;
        });
    }

    static final class Job {
        final String id;
        final String key;
        volatile String status = "queued";
        volatile RouteProgress progress;
        volatile String error;
        volatile Route route;

        Job(String id, String key, int days) {
            this.id = id;
            this.key = key;
            this.progress = new RouteProgress("Queued", 0, 0, days);
        }

        RouteJobView view() {
            return new RouteJobView(id, status, progress, error, route);
        }
    }

    public RouteJobView start(String vesselId, LocalDate from, LocalDate to, double accuracyDeg) {
        String key = vesselId + "_" + from + "_" + to + "_" + RouteBuilder.fmt(accuracyDeg);
        int days = (int) (to.toEpochDay() - from.toEpochDay()) + 1;

        Optional<Route> cached = cachedRoute(key, to);
        if (cached.isPresent()) {
            Job job = new Job(UUID.randomUUID().toString(), key, days);
            job.route = cached.get();
            job.status = "done";
            job.progress = new RouteProgress("Done (from cache)", 0, cached.get().points().size(), days);
            jobs.put(job.id, job);
            log.info("Route {} served from cache: 0 GFW calls", key);
            return job.view();
        }
        String running = activeByKey.get(key);
        if (running != null && jobs.containsKey(running)) {
            return jobs.get(running).view();
        }
        Job job = new Job(UUID.randomUUID().toString(), key, days);
        jobs.put(job.id, job);
        activeByKey.put(key, job.id);
        pool.submit(() -> runJob(job, vesselId, from, to, accuracyDeg));
        return job.view();
    }

    public Optional<RouteJobView> get(String jobId) {
        return Optional.ofNullable(jobs.get(jobId)).map(Job::view);
    }

    private void runJob(Job job, String vesselId, LocalDate from, LocalDate to, double accuracyDeg) {
        job.status = "running";
        try {
            Route route = builder.build(vesselId, from, to, accuracyDeg, p -> job.progress = p);
            cache.put(NAMESPACE, job.key, json.writeValueAsBytes(route));
            job.route = route;
            job.status = "done";
        } catch (GfwException e) {
            log.warn("Route {} failed: {}", job.key, e.getMessage());
            job.error = e.getMessage();
            job.status = "failed";
        } catch (RuntimeException e) {
            log.error("Route {} failed", job.key, e);
            job.error = "Building the route failed: " + e.getMessage();
            job.status = "failed";
        } finally {
            activeByKey.remove(job.key, job.id);
        }
    }

    private Optional<Route> cachedRoute(String key, LocalDate to) {
        Duration maxAge = to.isBefore(LocalDate.now().minusDays(10)) ? null : Duration.ofHours(12);
        return cache.get(NAMESPACE, key, maxAge).flatMap(bytes -> {
            try {
                return Optional.of(json.readValue(bytes, Route.class));
            } catch (RuntimeException e) {
                log.warn("Ignoring unreadable cached route {}: {}", key, e.getMessage());
                return Optional.empty();
            }
        });
    }

    @PreDestroy
    void shutdown() {
        pool.shutdownNow();
    }
}
