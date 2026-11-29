package com.OnETA.controller;

import com.OnETA.common.error.ErrorCode;
import com.OnETA.common.exception.GlobalException;
import com.OnETA.common.exception.GlobalExceptionHandler;
import com.OnETA.config.SecurityConfig;
import com.OnETA.dto.bus.BusLocationResponseDto;
import com.OnETA.dto.bus.BusRouteStationResponseDto;
import com.OnETA.entity.Role;
import com.OnETA.security.*;
import com.OnETA.service.CustomOAuth2UserService;
import com.OnETA.service.SeoulBusLocationService;
import com.OnETA.service.SeoulBusRouteSearchService;
import com.OnETA.service.SeoulBusRouteStationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringJUnitWebConfig(classes = BusRouteControllerTest.TestConfig.class)
@TestPropertySource(properties = {
        "jwt.secret=test-secret-key-for-bus-route-controller-tests-1234567890",
        "jwt.access-expiration=3600000",
        "jwt.refresh-expiration=1209600000"
})
class BusRouteControllerTest {

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private JwtProvider jwtProvider;

    @Autowired
    private SeoulBusRouteStationService stationService;

    @Autowired
    private SeoulBusLocationService locationService;

    private MockMvc mvc;
    private String accessToken;

    @BeforeEach
    void setUp() {
        reset(stationService, locationService);
        this.mvc = MockMvcBuilders.webAppContextSetup(context)
                .apply(springSecurity())
                .build();
        this.accessToken = jwtProvider.createAccessToken("tester@on-eta.com", Role.USER.getKey());
    }

    @Test
    void unauthenticatedRequestsToStationsAndLocationsReturn401() throws Exception {
        mvc.perform(get("/api/bus-routes/100100118/stations"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("C007"));

        mvc.perform(get("/api/bus-routes/100100118/locations"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("C007"));
    }

    @Test
    void getBusStationsReturnsStationsWithCoordinates() throws Exception {
        BusRouteStationResponseDto response = BusRouteStationResponseDto.builder()
                .routeId("100100118")
                .routeNm("753")
                .turnaroundSeq(52)
                .stations(List.of(
                        BusRouteStationResponseDto.StationInfo.builder()
                                .seq(1)
                                .stationId("111000299")
                                .stationNm("구산동사거리")
                                .arsId("12390")
                                .gpsX(126.9122339199)
                                .gpsY(37.6142712329)
                                .transYn("N")
                                .direction("상도동")
                                .build(),
                        BusRouteStationResponseDto.StationInfo.builder()
                                .seq(52)
                                .stationId("119000077")
                                .stationNm("숭실대중문앞")
                                .arsId("20170")
                                .gpsX(126.9572808442)
                                .gpsY(37.4953183557)
                                .transYn("Y")
                                .direction("상도동")
                                .build()
                ))
                .build();

        when(stationService.getRouteStations("100100118")).thenReturn(response);

        mvc.perform(get("/api/bus-routes/100100118/stations")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("SUCCESS"))
                .andExpect(jsonPath("$.data.routeId").value("100100118"))
                .andExpect(jsonPath("$.data.routeNm").value("753"))
                .andExpect(jsonPath("$.data.turnaroundSeq").value(52))
                .andExpect(jsonPath("$.data.stations.length()").value(2))
                .andExpect(jsonPath("$.data.stations[0].seq").value(1))
                .andExpect(jsonPath("$.data.stations[0].stationId").value("111000299"))
                .andExpect(jsonPath("$.data.stations[0].stationNm").value("구산동사거리"))
                .andExpect(jsonPath("$.data.stations[0].arsId").value("12390"))
                .andExpect(jsonPath("$.data.stations[0].gpsX").value(126.9122339199))
                .andExpect(jsonPath("$.data.stations[0].gpsY").value(37.6142712329))
                .andExpect(jsonPath("$.data.stations[0].transYn").value("N"))
                .andExpect(jsonPath("$.data.stations[0].direction").value("상도동"))
                .andExpect(jsonPath("$.data.stations[1].seq").value(52))
                .andExpect(jsonPath("$.data.stations[1].transYn").value("Y"));
    }

    @Test
    void getBusLocationsReturnsActiveBusesWithGpsCoordinates() throws Exception {
        BusLocationResponseDto response = BusLocationResponseDto.builder()
                .routeId("100100586")
                .depotDeparted(false)
                .turnaroundDeparted(false)
                .activeBuses(List.of(
                        BusLocationResponseDto.BusPosition.builder()
                                .plainNo("서울74사2543")
                                .sectOrd(22)
                                .atStop(false)
                                .gpsX(126.88759)
                                .gpsY(37.545525)
                                .build()
                ))
                .build();

        when(locationService.getRealTimeBusLocations("100100586")).thenReturn(response);

        mvc.perform(get("/api/bus-routes/100100586/locations")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("SUCCESS"))
                .andExpect(jsonPath("$.data.routeId").value("100100586"))
                .andExpect(jsonPath("$.data.activeBuses.length()").value(1))
                .andExpect(jsonPath("$.data.activeBuses[0].plainNo").value("서울74사2543"))
                .andExpect(jsonPath("$.data.activeBuses[0].sectOrd").value(22))
                .andExpect(jsonPath("$.data.activeBuses[0].atStop").value(false))
                .andExpect(jsonPath("$.data.activeBuses[0].gpsX").value(126.88759))
                .andExpect(jsonPath("$.data.activeBuses[0].gpsY").value(37.545525));
    }

    @Test
    void getBusStationsRejectsBlankOrUnknownRouteIdWith400() throws Exception {
        mvc.perform(get("/api/bus-routes/   /stations")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("C002"));

        when(stationService.getRouteStations("999999999"))
                .thenThrow(new GlobalException(ErrorCode.INVALID_INPUT_VALUE, "해당 노선 정보를 찾을 수 없습니다."));

        mvc.perform(get("/api/bus-routes/999999999/stations")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("C002"));
    }

    @Configuration
    @EnableWebMvc
    @Import({
            SecurityConfig.class,
            BusRouteController.class,
            GlobalExceptionHandler.class,
            CustomAuthenticationEntryPoint.class,
            CustomAccessDeniedHandler.class,
            OAuth2RedirectUriValidator.class,
            CookieAuthorizationRequestRepository.class
    })
    static class TestConfig {

        @Bean
        SeoulBusRouteSearchService seoulBusRouteSearchService() {
            return mock(SeoulBusRouteSearchService.class);
        }

        @Bean
        SeoulBusLocationService seoulBusLocationService() {
            return mock(SeoulBusLocationService.class);
        }

        @Bean
        SeoulBusRouteStationService seoulBusRouteStationService() {
            return mock(SeoulBusRouteStationService.class);
        }

        @Bean
        CustomOAuth2UserService customOAuth2UserService() {
            return mock(CustomOAuth2UserService.class);
        }

        @Bean
        OAuth2SuccessHandler oAuth2SuccessHandler() {
            return mock(OAuth2SuccessHandler.class);
        }

        @Bean
        OAuth2FailureHandler oAuth2FailureHandler() {
            return mock(OAuth2FailureHandler.class);
        }

        @Bean
        static PropertySourcesPlaceholderConfigurer propertySourcesPlaceholderConfigurer() {
            return new PropertySourcesPlaceholderConfigurer();
        }

        @Bean
        JwtProvider jwtProvider() {
            return new JwtProvider();
        }

        @Bean
        ClientRegistrationRepository clientRegistrationRepository() {
            ClientRegistration google = ClientRegistration.withRegistrationId("google")
                    .clientId("test-client-id")
                    .clientSecret("test-client-secret")
                    .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                    .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                    .scope("profile", "email")
                    .authorizationUri("https://accounts.google.com/o/oauth2/v2/auth")
                    .tokenUri("https://oauth2.googleapis.com/token")
                    .userInfoUri("https://www.googleapis.com/oauth2/v3/userinfo")
                    .userNameAttributeName("sub")
                    .clientName("Google")
                    .build();
            return new InMemoryClientRegistrationRepository(google);
        }
    }
}
