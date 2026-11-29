package com.OnETA.service;

import com.OnETA.common.error.ErrorCode;
import com.OnETA.common.exception.GlobalException;
import com.OnETA.dto.bus.BusRouteStationResponseDto;
import com.OnETA.entity.SeoulBusRoute;
import com.OnETA.repository.SeoulBusRouteRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class SeoulBusRouteStationServiceTest {

    private static final String TEST_URL = "https://seoul-bus.test/getStaionByRoute";
    private static final String ENCODED_KEY = "abc%2Fdef%2B123%3D%3D";

    private RestTemplate restTemplate;
    private MockRestServiceServer server;
    private SeoulBusRouteRepository routeRepository;
    private AtomicReference<Instant> currentInstant;
    private SeoulBusRouteStationService service;

    @BeforeEach
    void setUp() {
        restTemplate = new RestTemplate();
        server = MockRestServiceServer.bindTo(restTemplate).build();
        routeRepository = mock(SeoulBusRouteRepository.class);
        currentInstant = new AtomicReference<>(Instant.parse("2026-11-30T02:00:00Z"));
        Clock mutableClock = new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneId.of("Asia/Seoul");
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return currentInstant.get();
            }
        };
        service = new SeoulBusRouteStationService(restTemplate, routeRepository, ENCODED_KEY, TEST_URL, mutableClock);
    }

    @Test
    void parsesSortsAndNormalizesStationsAndResolvesTurnaroundFallback() {
        // DB turnaroundSeq is null -> should fall back to station with transYn == "Y"
        when(routeRepository.findById("100100118")).thenReturn(Optional.of(
                new SeoulBusRoute("100100118", "753", "구산동", "상도동", "10", null)
        ));

        String json = """
                {
                  "msgHeader": {"headerCd": "0", "headerMsg": "정상적으로 처리되었습니다."},
                  "msgBody": {
                    "itemList": [
                      {
                        "busRouteId": "100100118",
                        "busRouteNm": "753",
                        "seq": "52",
                        "station": "119000077",
                        "arsId": "20170",
                        "stationNm": "숭실대중문앞",
                        "gpsX": "126.9572808442",
                        "gpsY": "37.4953183557",
                        "direction": "상도동",
                        "transYn": "Y"
                      },
                      {
                        "busRouteId": "100100118",
                        "busRouteNm": "753",
                        "seq": "1",
                        "station": "111000299",
                        "arsId": "12390",
                        "stationNm": "구산동사거리",
                        "gpsX": "126.9122339199",
                        "gpsY": "37.6142712329",
                        "direction": "상도동",
                        "transYn": "N"
                      },
                      {
                        "busRouteId": "100100118",
                        "busRouteNm": "753",
                        "seq": "26",
                        "station": "113000508",
                        "arsId": " ",
                        "stationNm": "합정역(가상)",
                        "gpsX": "126.910155",
                        "gpsY": "37.547751",
                        "direction": "상도동",
                        "transYn": "N"
                      }
                    ]
                  }
                }
                """;

        server.expect(requestTo(TEST_URL + "?ServiceKey=" + ENCODED_KEY + "&busRouteId=100100118&resultType=json"))
                .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));

        BusRouteStationResponseDto result = service.getRouteStations("100100118");

        assertThat(result.getRouteId()).isEqualTo("100100118");
        assertThat(result.getRouteNm()).isEqualTo("753");
        assertThat(result.getTurnaroundSeq()).isEqualTo(52);
        assertThat(result.getStations()).hasSize(3);

        // Sorted ascending by seq: 1, 26, 52
        BusRouteStationResponseDto.StationInfo first = result.getStations().get(0);
        assertThat(first.getSeq()).isEqualTo(1);
        assertThat(first.getStationId()).isEqualTo("111000299");
        assertThat(first.getStationNm()).isEqualTo("구산동사거리");
        assertThat(first.getArsId()).isEqualTo("12390");
        assertThat(first.getGpsX()).isEqualTo(126.9122339199);
        assertThat(first.getGpsY()).isEqualTo(37.6142712329);
        assertThat(first.getTransYn()).isEqualTo("N");
        assertThat(first.getDirection()).isEqualTo("상도동");

        // Virtual stop blank arsId normalized to null
        BusRouteStationResponseDto.StationInfo virtualStop = result.getStations().get(1);
        assertThat(virtualStop.getSeq()).isEqualTo(26);
        assertThat(virtualStop.getStationNm()).isEqualTo("합정역(가상)");
        assertThat(virtualStop.getArsId()).isNull();
        assertThat(virtualStop.getGpsX()).isEqualTo(126.910155);
        assertThat(virtualStop.getGpsY()).isEqualTo(37.547751);

        BusRouteStationResponseDto.StationInfo turnaround = result.getStations().get(2);
        assertThat(turnaround.getSeq()).isEqualTo(52);
        assertThat(turnaround.getStationNm()).isEqualTo("숭실대중문앞");
        assertThat(turnaround.getTransYn()).isEqualTo("Y");

        server.verify();
    }

    @Test
    void cachesStationsForThirtyMinutesAndRefreshesAfterExpiry() {
        when(routeRepository.findById("100100118")).thenReturn(Optional.of(
                new SeoulBusRoute("100100118", "753", "구산동", "상도동", "10", 52)
        ));

        String initialJson = """
                {
                  "msgHeader": {"headerCd": "0", "headerMsg": "정상적으로 처리되었습니다."},
                  "msgBody": {
                    "itemList": [
                      {
                        "seq": "1",
                        "station": "111000299",
                        "arsId": "12390",
                        "stationNm": "구산동사거리",
                        "gpsX": "126.9122339199",
                        "gpsY": "37.6142712329",
                        "transYn": "N"
                      }
                    ]
                  }
                }
                """;

        String refreshedJson = """
                {
                  "msgHeader": {"headerCd": "0", "headerMsg": "정상적으로 처리되었습니다."},
                  "msgBody": {
                    "itemList": [
                      {
                        "seq": "1",
                        "station": "111000299",
                        "arsId": "12390",
                        "stationNm": "구산동사거리(변경)",
                        "gpsX": "126.9122339199",
                        "gpsY": "37.6142712329",
                        "transYn": "N"
                      }
                    ]
                  }
                }
                """;

        server.expect(requestTo(TEST_URL + "?ServiceKey=" + ENCODED_KEY + "&busRouteId=100100118&resultType=json"))
                .andRespond(withSuccess(initialJson, MediaType.APPLICATION_JSON));
        server.expect(requestTo(TEST_URL + "?ServiceKey=" + ENCODED_KEY + "&busRouteId=100100118&resultType=json"))
                .andRespond(withSuccess(refreshedJson, MediaType.APPLICATION_JSON));

        // 1st call -> hits external API
        BusRouteStationResponseDto firstCall = service.getRouteStations("100100118");
        assertThat(firstCall.getStations().get(0).getStationNm()).isEqualTo("구산동사거리");

        // 2nd call 10 minutes later -> served from cache (no external call)
        currentInstant.set(currentInstant.get().plus(Duration.ofMinutes(10)));
        BusRouteStationResponseDto secondCall = service.getRouteStations("100100118");
        assertThat(secondCall.getStations().get(0).getStationNm()).isEqualTo("구산동사거리");

        // 3rd call 31 minutes after initial -> cache expired, hits external API again
        currentInstant.set(currentInstant.get().plus(Duration.ofMinutes(21)));
        BusRouteStationResponseDto thirdCall = service.getRouteStations("100100118");
        assertThat(thirdCall.getStations().get(0).getStationNm()).isEqualTo("구산동사거리(변경)");

        server.verify();
    }

    @Test
    void returnsEmptyListWithoutCachingWhenHeaderCodeIs4() {
        when(routeRepository.findById("100100118")).thenReturn(Optional.of(
                new SeoulBusRoute("100100118", "753", "구산동", "상도동", "10", 52)
        ));

        String emptyJson = """
                {
                  "msgHeader": {"headerCd": "4", "headerMsg": "결과가 없습니다."},
                  "msgBody": {"itemList": null}
                }
                """;

        server.expect(requestTo(TEST_URL + "?ServiceKey=" + ENCODED_KEY + "&busRouteId=100100118&resultType=json"))
                .andRespond(withSuccess(emptyJson, MediaType.APPLICATION_JSON));
        server.expect(requestTo(TEST_URL + "?ServiceKey=" + ENCODED_KEY + "&busRouteId=100100118&resultType=json"))
                .andRespond(withSuccess(emptyJson, MediaType.APPLICATION_JSON));

        assertThat(service.getRouteStations("100100118").getStations()).isEmpty();
        assertThat(service.getRouteStations("100100118").getStations()).isEmpty();
        server.verify();
    }

    @Test
    void rejectsUnknownRouteWithoutCallingExternalApi() {
        when(routeRepository.findById("999999999")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getRouteStations("999999999"))
                .isInstanceOf(GlobalException.class)
                .extracting(e -> ((GlobalException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_INPUT_VALUE);

        server.verify();
    }

    @Test
    void throwsInternalServerErrorWhenApiReturnsErrorHeaderCode() {
        when(routeRepository.findById("100100118")).thenReturn(Optional.of(
                new SeoulBusRoute("100100118", "753", "구산동", "상도동", "10", 52)
        ));

        String errorJson = """
                {
                  "msgHeader": {"headerCd": "30", "headerMsg": "SERVICE KEY IS NOT REGISTERED ERROR."}
                }
                """;

        server.expect(requestTo(TEST_URL + "?ServiceKey=" + ENCODED_KEY + "&busRouteId=100100118&resultType=json"))
                .andRespond(withSuccess(errorJson, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> service.getRouteStations("100100118"))
                .isInstanceOf(GlobalException.class)
                .extracting(e -> ((GlobalException) e).getErrorCode())
                .isEqualTo(ErrorCode.INTERNAL_SERVER_ERROR);

        server.verify();
    }
}
