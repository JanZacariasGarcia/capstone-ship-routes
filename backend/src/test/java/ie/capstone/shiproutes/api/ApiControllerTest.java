package ie.capstone.shiproutes.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ie.capstone.shiproutes.config.AppProperties;
import ie.capstone.shiproutes.model.RouteJobView;
import ie.capstone.shiproutes.model.RouteRequest;
import ie.capstone.shiproutes.route.RouteJobService;
import ie.capstone.shiproutes.route.VesselService;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class ApiControllerTest {

    final VesselService vessels = mock(VesselService.class);
    final RouteJobService routes = mock(RouteJobService.class);
    final ApiController api = new ApiController(vessels, routes,
            new AppProperties(null, null, null, null, new AppProperties.Route(400, 2)));

    @Test
    void healthSaysOk() {
        assertEquals("ok", api.health());
    }

    @Test
    void startsARouteWithTheDefaultAccuracy() {
        when(routes.start(any(), any(), any(), anyDouble())).thenReturn(new RouteJobView("j", "running", null, null, null));
        var res = api.startRoute(new RouteRequest("bfbe8607a-aaf2", LocalDate.of(2023, 8, 4), LocalDate.of(2023, 8, 28), null));
        assertEquals(202, res.getStatusCode().value());
        verify(routes).start(eq("bfbe8607a-aaf2"), eq(LocalDate.of(2023, 8, 4)), eq(LocalDate.of(2023, 8, 28)), eq(10.0));
    }

    @Test
    void rejectsBadRequests() {
        LocalDate d = LocalDate.of(2023, 8, 4);
        assertThrows(ApiController.BadRequest.class, () -> api.startRoute(new RouteRequest(null, d, d, null)));
        assertThrows(ApiController.BadRequest.class, () -> api.startRoute(new RouteRequest("../etc", d, d, null)));
        assertThrows(ApiController.BadRequest.class, () -> api.startRoute(new RouteRequest("v", d, d.minusDays(1), null)));
        assertThrows(ApiController.BadRequest.class, () -> api.startRoute(new RouteRequest("v", LocalDate.of(2011, 12, 31), d, null)));
        assertThrows(ApiController.BadRequest.class, () -> api.startRoute(new RouteRequest("v", d, LocalDate.now().plusDays(1), null)));
        assertThrows(ApiController.BadRequest.class, () -> api.startRoute(new RouteRequest("v", LocalDate.of(2020, 1, 1), LocalDate.of(2021, 6, 1), null)));
        assertThrows(ApiController.BadRequest.class, () -> api.startRoute(new RouteRequest("v", d, d, 3.0)));
    }
}
