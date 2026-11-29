package com.OnETA.service;

import com.OnETA.config.RestTemplateConfig;
import com.OnETA.controller.BusRouteController;
import com.OnETA.dto.bus.BusLocationResponseDto;
import com.OnETA.dto.bus.BusRouteStationResponseDto;
import com.OnETA.entity.SeoulBusRoute;
import com.OnETA.repository.SeoulBusRouteRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Opt-in live verification against Seoul TOPIS Open APIs (ws.bus.go.kr).
 * Skipped in normal CI builds unless LIVE_SEOUL_BUS_TEST=true is explicitly
 * set.
 */
@EnabledIfEnvironmentVariable(named = "LIVE_SEOUL_BUS_TEST", matches = "true")
class SeoulBusLiveApiTest {

    private static String loadServiceKey() throws Exception {
        String envKey = System.getenv("PUBLICDATA_API_KEY");
        if (envKey != null && !envKey.isBlank()) {
            return envKey.trim();
        }
        String yml = Files.readString(Path.of("src/main/resources/application.yml"));
        Matcher matcher = Pattern.compile("service-key:\\s*\"([^\"]+)\"").matcher(yml);
        if (!matcher.find()) {
            throw new IllegalStateException("api.seoul-bus.service-key not found in application.yml");
        }
        return matcher.group(1);
    }

    @Test
    void fetchesRealRouteStationsWithCoordinatesFromSeoulApi() throws Exception {
        RestTemplate restTemplate = new RestTemplateConfig().restTemplate();
        SeoulBusRouteRepository routeRepository = mock(SeoulBusRouteRepository.class);
        when(routeRepository.findById("100100118")).thenReturn(Optional.of(
                new SeoulBusRoute("100100118", "753", "구산동", "상도동", "10", null)));

        SeoulBusRouteStationService stationService = new SeoulBusRouteStationService(restTemplate, routeRepository,
                loadServiceKey());

        BusRouteStationResponseDto response = stationService.getRouteStations("100100118");

        assertThat(response.getRouteId()).isEqualTo("100100118");
        assertThat(response.getRouteNm()).isEqualTo("753");
        assertThat(response.getTurnaroundSeq()).isNotNull().isPositive();
        assertThat(response.getStations()).hasSizeGreaterThan(50);
        assertThat(response.getStations()).allSatisfy(station -> {
            assertThat(station.getSeq()).isPositive();
            assertThat(station.getStationNm()).isNotBlank();
            assertThat(station.getGpsX()).isBetween(126.5, 127.5);
            assertThat(station.getGpsY()).isBetween(37.2, 37.9);
            assertThat(station.getTransYn()).isIn("Y", "N");
        });
        assertThat(response.getStations())
                .anySatisfy(station -> assertThat(station.getTransYn()).isEqualTo("Y"));

        // Verify cache hit on second call
        BusRouteStationResponseDto cached = stationService.getRouteStations("100100118");
        assertThat(cached.getStations()).hasSize(response.getStations().size());
    }

    @Test
    void fetchesRealBusLocationsWithGpsCoordinatesFromSeoulApi() throws Exception {
        RestTemplate restTemplate = new RestTemplateConfig().restTemplate();
        SeoulBusRouteRepository routeRepository = mock(SeoulBusRouteRepository.class);
        when(routeRepository.findById("100100586")).thenReturn(Optional.of(
                new SeoulBusRoute("100100586", "N26", "강서공영차고지", "중랑공영차고지", "25", 67)));

        SeoulBusLocationService locationService = new SeoulBusLocationService(restTemplate, routeRepository,
                loadServiceKey());

        BusLocationResponseDto response = locationService.getRealTimeBusLocations("100100586");

        assertThat(response.getRouteId()).isEqualTo("100100586");
        assertThat(response.getActiveBuses()).isNotNull();
        // If buses are currently operating (e.g., nighttime for N26), verify valid
        // Seoul WGS84 GPS coordinates
        response.getActiveBuses().forEach(bus -> {
            assertThat(bus.getPlainNo()).isNotBlank();
            assertThat(bus.getSectOrd()).isPositive();
            assertThat(bus.getGpsX()).isBetween(126.5, 127.5);
            assertThat(bus.getGpsY()).isBetween(37.2, 37.9);
        });
    }

    @Test
    void controllerEndpointsReturnLiveStationsAndLocationsJson() throws Exception {
        RestTemplate restTemplate = new RestTemplateConfig().restTemplate();
        String serviceKey = loadServiceKey();
        SeoulBusRouteRepository routeRepository = mock(SeoulBusRouteRepository.class);
        when(routeRepository.findById("100100586")).thenReturn(Optional.of(
                new SeoulBusRoute("100100586", "N26", "강서공영차고지", "중랑공영차고지", "25", 67)));

        SeoulBusRouteSearchService searchService = mock(SeoulBusRouteSearchService.class);
        SeoulBusLocationService locationService = new SeoulBusLocationService(restTemplate, routeRepository,
                serviceKey);
        SeoulBusRouteStationService stationService = new SeoulBusRouteStationService(restTemplate, routeRepository,
                serviceKey);
        BusRouteController controller = new BusRouteController(searchService, locationService, stationService);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller).build();

        MvcResult stationsRes = mvc.perform(get("/api/bus-routes/100100586/stations"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("SUCCESS"))
                .andExpect(jsonPath("$.data.routeId").value("100100586"))
                .andExpect(jsonPath("$.data.routeNm").value("N26"))
                .andExpect(jsonPath("$.data.turnaroundSeq").value(67))
                .andExpect(jsonPath("$.data.stations[0].seq").value(1))
                .andExpect(jsonPath("$.data.stations[0].stationNm").isNotEmpty())
                .andExpect(jsonPath("$.data.stations[0].gpsX").isNumber())
                .andExpect(jsonPath("$.data.stations[0].gpsY").isNumber())
                .andExpect(jsonPath("$.data.stations[0].transYn").isNotEmpty())
                .andReturn();

        MvcResult locationsRes = mvc.perform(get("/api/bus-routes/100100586/locations"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("SUCCESS"))
                .andExpect(jsonPath("$.data.routeId").value("100100586"))
                .andExpect(jsonPath("$.data.activeBuses").isArray())
                .andReturn();

        String locationsBody = locationsRes.getResponse().getContentAsString();
        assertThat(stationsRes.getResponse().getContentAsString()).contains("\"gpsX\"", "\"gpsY\"",
                "\"transYn\":\"Y\"");
        System.out.println("[LIVE /stations sample length] " + stationsRes.getResponse().getContentAsString().length());
        System.out.println("[LIVE /locations body] " + locationsBody);
    }
}
