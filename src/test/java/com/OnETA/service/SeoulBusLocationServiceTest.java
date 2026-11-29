package com.OnETA.service;

import com.OnETA.common.error.ErrorCode;
import com.OnETA.common.exception.GlobalException;
import com.OnETA.dto.bus.BusLocationResponseDto;
import com.OnETA.entity.SeoulBusRoute;
import com.OnETA.repository.SeoulBusRouteRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class SeoulBusLocationServiceTest {

    private static final String TEST_URL = "https://seoul-bus.test/getBusPosByRtid";
    private static final String ENCODED_KEY = "abc%2Fdef%2B123%3D%3D";

    private RestTemplate restTemplate;
    private MockRestServiceServer server;
    private SeoulBusRouteRepository routeRepository;
    private SeoulBusLocationService service;

    @BeforeEach
    void setUp() {
        restTemplate = new RestTemplate();
        server = MockRestServiceServer.bindTo(restTemplate).build();
        routeRepository = mock(SeoulBusRouteRepository.class);
        service = new SeoulBusLocationService(restTemplate, routeRepository, ENCODED_KEY, TEST_URL);
    }

    @Test
    void parsesGpsCoordinatesAndDepartureStatusFromBusPositions() {
        when(routeRepository.findById("100100586")).thenReturn(Optional.of(
                new SeoulBusRoute("100100586", "N26", "강서공영차고지", "중랑공영차고지", "25", 67)
        ));

        String json = """
                {
                  "msgHeader": {"headerCd": "0", "headerMsg": "정상적으로 처리되었습니다.", "itemCount": 0},
                  "msgBody": {
                    "itemList": [
                      {
                        "plainNo": "서울74사2543",
                        "sectOrd": "2",
                        "stopFlag": "1",
                        "dataTm": "20261130015838",
                        "vehId": "113062093",
                        "gpsX": "126.88759",
                        "gpsY": "37.545525"
                      },
                      {
                        "plainNo": "서울74사2536",
                        "sectOrd": "67",
                        "stopFlag": "0",
                        "dataTm": "20261130015827",
                        "vehId": "113062092",
                        "gpsX": "126.946353",
                        "gpsY": "37.556697"
                      }
                    ]
                  }
                }
                """;

        server.expect(requestTo(TEST_URL + "?ServiceKey=" + ENCODED_KEY + "&busRouteId=100100586&resultType=json"))
                .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));

        BusLocationResponseDto result = service.getRealTimeBusLocations("100100586");

        assertThat(result.getRouteId()).isEqualTo("100100586");
        assertThat(result.isDepotDeparted()).isTrue();
        assertThat(result.getDepotDepartedBusNo()).isEqualTo("서울74사2543");
        assertThat(result.isTurnaroundDeparted()).isTrue();
        assertThat(result.getTurnaroundDepartedBusNo()).isEqualTo("서울74사2536");
        assertThat(result.getActiveBuses()).hasSize(2);

        BusLocationResponseDto.BusPosition first = result.getActiveBuses().get(0);
        assertThat(first.getPlainNo()).isEqualTo("서울74사2543");
        assertThat(first.getSectOrd()).isEqualTo(2);
        assertThat(first.isAtStop()).isTrue();
        assertThat(first.getGpsX()).isEqualTo(126.88759);
        assertThat(first.getGpsY()).isEqualTo(37.545525);

        BusLocationResponseDto.BusPosition second = result.getActiveBuses().get(1);
        assertThat(second.getPlainNo()).isEqualTo("서울74사2536");
        assertThat(second.getSectOrd()).isEqualTo(67);
        assertThat(second.isAtStop()).isFalse();
        assertThat(second.getGpsX()).isEqualTo(126.946353);
        assertThat(second.getGpsY()).isEqualTo(37.556697);

        server.verify();
    }

    @Test
    void handlesMissingOrMalformedCoordinatesGracefullyWithoutFailing() {
        when(routeRepository.findById("100100586")).thenReturn(Optional.of(
                new SeoulBusRoute("100100586", "N26", "강서공영차고지", "중랑공영차고지", "25", 67)
        ));

        String json = """
                {
                  "msgHeader": {"headerCd": "0", "headerMsg": "정상적으로 처리되었습니다."},
                  "msgBody": {
                    "itemList": [
                      {
                        "plainNo": "서울74사1111",
                        "sectOrd": "10",
                        "stopFlag": "0",
                        "gpsX": "",
                        "gpsY": null
                      },
                      {
                        "plainNo": "서울74사2222",
                        "sectOrd": "11",
                        "stopFlag": "1",
                        "gpsX": "NaN",
                        "gpsY": "invalid"
                      }
                    ]
                  }
                }
                """;

        server.expect(requestTo(TEST_URL + "?ServiceKey=" + ENCODED_KEY + "&busRouteId=100100586&resultType=json"))
                .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));

        BusLocationResponseDto result = service.getRealTimeBusLocations("100100586");

        assertThat(result.getActiveBuses()).hasSize(2);
        assertThat(result.getActiveBuses().get(0).getGpsX()).isNull();
        assertThat(result.getActiveBuses().get(0).getGpsY()).isNull();
        assertThat(result.getActiveBuses().get(1).getGpsX()).isNull();
        assertThat(result.getActiveBuses().get(1).getGpsY()).isNull();
        server.verify();
    }

    @Test
    void returnsEmptyActiveBusesWhenSeoulApiReturnsHeaderCode4() {
        when(routeRepository.findById("100100118")).thenReturn(Optional.of(
                new SeoulBusRoute("100100118", "753", "구산동", "상도동", "10", 52)
        ));

        String json = """
                {
                  "msgHeader": {"headerCd": "4", "headerMsg": "결과가 없습니다.", "itemCount": 0},
                  "msgBody": {"itemList": null}
                }
                """;

        server.expect(requestTo(TEST_URL + "?ServiceKey=" + ENCODED_KEY + "&busRouteId=100100118&resultType=json"))
                .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));

        BusLocationResponseDto result = service.getRealTimeBusLocations("100100118");

        assertThat(result.getRouteId()).isEqualTo("100100118");
        assertThat(result.isDepotDeparted()).isFalse();
        assertThat(result.isTurnaroundDeparted()).isFalse();
        assertThat(result.getActiveBuses()).isEmpty();
        server.verify();
    }

    @Test
    void encodesUnencodedServiceKeyWhenCallingSeoulApi() {
        SeoulBusLocationService rawKeyService = new SeoulBusLocationService(
                restTemplate, routeRepository, "abc/def+123==", TEST_URL);
        when(routeRepository.findById("100100118")).thenReturn(Optional.of(
                new SeoulBusRoute("100100118", "753", "구산동", "상도동", "10", 52)
        ));

        String json = """
                {
                  "msgHeader": {"headerCd": "4", "headerMsg": "결과가 없습니다."},
                  "msgBody": {"itemList": null}
                }
                """;

        server.expect(requestTo(TEST_URL + "?ServiceKey=" + ENCODED_KEY + "&busRouteId=100100118&resultType=json"))
                .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));

        BusLocationResponseDto result = rawKeyService.getRealTimeBusLocations("100100118");
        assertThat(result.getActiveBuses()).isEmpty();
        server.verify();
    }

    @Test
    void rejectsUnknownRouteWithoutCallingExternalApi() {
        when(routeRepository.findById("999999999")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getRealTimeBusLocations("999999999"))
                .isInstanceOf(GlobalException.class)
                .extracting(e -> ((GlobalException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_INPUT_VALUE);

        server.verify();
    }

    @Test
    void throwsInternalServerErrorWhenSeoulApiReturnsErrorHeaderCode() {
        when(routeRepository.findById("100100118")).thenReturn(Optional.of(
                new SeoulBusRoute("100100118", "753", "구산동", "상도동", "10", 52)
        ));

        String json = """
                {
                  "msgHeader": {"headerCd": "22", "headerMsg": "LIMITED NUMBER OF SERVICE REQUESTS EXCEEDS ERROR."}
                }
                """;

        server.expect(requestTo(TEST_URL + "?ServiceKey=" + ENCODED_KEY + "&busRouteId=100100118&resultType=json"))
                .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> service.getRealTimeBusLocations("100100118"))
                .isInstanceOf(GlobalException.class)
                .extracting(e -> ((GlobalException) e).getErrorCode())
                .isEqualTo(ErrorCode.INTERNAL_SERVER_ERROR);

        server.verify();
    }
}
