package com.OnETA.service;

import com.OnETA.common.error.ErrorCode;
import com.OnETA.common.exception.GlobalException;
import com.OnETA.dto.bus.BusLocationResponseDto;
import com.OnETA.dto.bus.BusPosApiResponseDto;
import com.OnETA.entity.SeoulBusRoute;
import com.OnETA.repository.SeoulBusRouteRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

@Slf4j
@Service
public class SeoulBusLocationService {

    private final RestTemplate restTemplate;
    private final SeoulBusRouteRepository seoulBusRouteRepository;
    private final String serviceKey;
    private final String baseUrl;

    private static final String BASE_URL = "http://ws.bus.go.kr/api/rest/buspos/getBusPosByRtid";

    @Autowired
    public SeoulBusLocationService(
            RestTemplate restTemplate,
            SeoulBusRouteRepository seoulBusRouteRepository,
            @Value("${api.seoul-bus.service-key}") String serviceKey) {
        this(restTemplate, seoulBusRouteRepository, serviceKey, BASE_URL);
    }

    SeoulBusLocationService(
            RestTemplate restTemplate,
            SeoulBusRouteRepository seoulBusRouteRepository,
            String serviceKey,
            String baseUrl) {
        this.restTemplate = restTemplate;
        this.seoulBusRouteRepository = seoulBusRouteRepository;
        this.serviceKey = serviceKey;
        this.baseUrl = baseUrl;
    }

    // 특정 노선 ID의 실시간 버스 위치들을 받아온 BusPosApiResponseDto 타입 response 속 ItemList 를
    // BusLocationResponseDto.BusPosition 타입 객체 리스트로 파싱
    // 해당 객체 리스트(BusLocationResponseDto.BusPosition) 중 각 객체의 메소드(isDepotDeparted, isTurnaroundDeparted)를 통해 필터링 한 뒤
    // 필터링 한 객체 나열(BusLocationResponseDto.BusPosition)들 속 각각에서 차량번호만 빼낸 String 타입 나열을 만든 뒤
    // 가장 첫 번째 String 데이터를 지역변수에 저장
    public BusLocationResponseDto getRealTimeBusLocations(String routeId) {
        if (routeId == null || routeId.trim().isEmpty()) {
            throw new GlobalException(ErrorCode.INVALID_INPUT_VALUE, "노선 ID가 유효하지 않습니다.");
        }
        String trimmedRouteId = routeId.trim();

        // 서울버스DB 노선 정보(turnaroundSeq) 가져오기
        SeoulBusRoute route = seoulBusRouteRepository.findById(trimmedRouteId)
                .orElseThrow(() -> new GlobalException(ErrorCode.INVALID_INPUT_VALUE, "해당 노선 정보를 찾을 수 없습니다."));

        Integer turnaroundSeq = route.getTurnaroundSeq();

        try {
            String encodedKey = encodeServiceKey(serviceKey);
            String encodedRouteId = URLEncoder.encode(trimmedRouteId, StandardCharsets.UTF_8);

            URI uri = UriComponentsBuilder.fromUriString(baseUrl)
                    .queryParam("ServiceKey", encodedKey)
                    .queryParam("busRouteId", encodedRouteId)
                    .queryParam("resultType", "json")
                    .build(true)
                    .toUri();

            // *** [서울특별시_버스위치정보조회 서비스] API 호출 ***
            com.OnETA.common.ExternalApiCallCounter.record("SEOUL_BUS", "location");
            BusPosApiResponseDto response = restTemplate.getForObject(uri, BusPosApiResponseDto.class);

            if (response != null && response.getMsgHeader() != null) {
                String headerCd = response.getMsgHeader().getHeaderCd();
                if (headerCd != null && !headerCd.isBlank()
                        && !"0".equals(headerCd) && !"4".equals(headerCd)) {
                    log.warn("노선 ID {} 실시간 위치 조회 실패 - headerCd={}, headerMsg={}",
                            trimmedRouteId, headerCd, response.getMsgHeader().getHeaderMsg());
                    throw new GlobalException(ErrorCode.INTERNAL_SERVER_ERROR, "실시간 버스 위치를 가져오는데 실패했습니다.");
                }
            }

            // 운행 중인 버스가 없는 경우
            if (response == null || response.getMsgBody() == null
                    || response.getMsgBody().getItemList() == null
                    || response.getMsgBody().getItemList().isEmpty()) {
                return BusLocationResponseDto.builder()
                        .routeId(trimmedRouteId)
                        .depotDeparted(false)
                        .turnaroundDeparted(false)
                        .activeBuses(List.of())
                        .build();
            }

            // API 데이터 파싱
            List<BusLocationResponseDto.BusPosition> activeBuses = response.getMsgBody().getItemList().stream()
                    .map(item -> BusLocationResponseDto.BusPosition.builder()
                            .plainNo(item.getPlainNo())
                            .sectOrd(Integer.parseInt(item.getSectOrd().trim()))
                            .atStop("1".equals(item.getStopFlag()))
                            .gpsX(parseCoordinate(item.getGpsX()))
                            .gpsY(parseCoordinate(item.getGpsY()))
                            .build())
                    .toList();

            // 차고지 출발 차량 찾기
            String depotBusNo = activeBuses.stream()
                    .filter(BusLocationResponseDto.BusPosition::isDepotDeparted)
                    .map(BusLocationResponseDto.BusPosition::getPlainNo)
                    .findFirst()
                    .orElse(null);

            // 회차지 출발 차량 찾기
            String turnaroundBusNo = activeBuses.stream()
                    .filter(bus -> bus.isTurnaroundDeparted(turnaroundSeq))
                    .map(BusLocationResponseDto.BusPosition::getPlainNo)
                    .findFirst()
                    .orElse(null);

            return BusLocationResponseDto.builder()
                    .routeId(trimmedRouteId)
                    .depotDeparted(depotBusNo != null)
                    .depotDepartedBusNo(depotBusNo)
                    .turnaroundDeparted(turnaroundBusNo != null)
                    .turnaroundDepartedBusNo(turnaroundBusNo)
                    .activeBuses(activeBuses)
                    .build();

        } catch (GlobalException e) {
            throw e;
        } catch (Exception e) {
            log.error("노선 ID {} 실시간 위치 조회 중 에러 발생: {}", trimmedRouteId, e.getClass().getSimpleName());
            throw new GlobalException(ErrorCode.INTERNAL_SERVER_ERROR, "실시간 버스 위치를 가져오는데 실패했습니다.");
        }
    }

    private static String encodeServiceKey(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) {
            throw new GlobalException(ErrorCode.INTERNAL_SERVER_ERROR, "서울 버스 API 인증키가 설정되지 않았습니다.");
        }
        String trimmed = rawKey.trim();
        return trimmed.contains("%") ? trimmed : URLEncoder.encode(trimmed, StandardCharsets.UTF_8);
    }

    private static Double parseCoordinate(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            double parsed = Double.parseDouble(value.trim());
            return Double.isFinite(parsed) ? parsed : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}