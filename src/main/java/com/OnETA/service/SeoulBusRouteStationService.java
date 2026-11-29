package com.OnETA.service;

import com.OnETA.common.ExternalApiCallCounter;
import com.OnETA.common.error.ErrorCode;
import com.OnETA.common.exception.GlobalException;
import com.OnETA.dto.bus.BusRouteStationApiResponseDto;
import com.OnETA.dto.bus.BusRouteStationResponseDto;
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
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Service
public class SeoulBusRouteStationService {

    private static final String STATION_URL = "http://ws.bus.go.kr/api/rest/busRouteInfo/getStaionByRoute";
    private static final Duration CACHE_TTL = Duration.ofMinutes(30);
    private static final int MAX_CACHE_SIZE = 200;

    private final RestTemplate restTemplate;
    private final SeoulBusRouteRepository seoulBusRouteRepository;
    private final String serviceKey;
    private final String stationUrl;
    private final Clock clock;
    private final Map<String, CachedStations> cache = new ConcurrentHashMap<>();

    @Autowired
    public SeoulBusRouteStationService(
            RestTemplate restTemplate,
            SeoulBusRouteRepository seoulBusRouteRepository,
            @Value("${api.seoul-bus.service-key}") String serviceKey) {
        this(restTemplate, seoulBusRouteRepository, serviceKey, STATION_URL, Clock.system(ZoneId.of("Asia/Seoul")));
    }

    SeoulBusRouteStationService(
            RestTemplate restTemplate,
            SeoulBusRouteRepository seoulBusRouteRepository,
            String serviceKey,
            String stationUrl,
            Clock clock) {
        this.restTemplate = restTemplate;
        this.seoulBusRouteRepository = seoulBusRouteRepository;
        this.serviceKey = serviceKey;
        this.stationUrl = stationUrl;
        this.clock = clock;
    }

    public BusRouteStationResponseDto getRouteStations(String routeId) {
        if (routeId == null || routeId.trim().isEmpty()) {
            throw new GlobalException(ErrorCode.INVALID_INPUT_VALUE, "노선 ID가 유효하지 않습니다.");
        }
        String trimmedRouteId = routeId.trim();

        SeoulBusRoute route = seoulBusRouteRepository.findById(trimmedRouteId)
                .orElseThrow(() -> new GlobalException(ErrorCode.INVALID_INPUT_VALUE, "해당 노선 정보를 찾을 수 없습니다."));

        Instant now = clock.instant();
        CachedStations cached = cache.get(trimmedRouteId);
        if (cached != null && cached.expiresAt().isAfter(now)) {
            return toResponseDto(route, cached.stations());
        }

        List<BusRouteStationResponseDto.StationInfo> stations = fetchRouteStations(trimmedRouteId);
        if (!stations.isEmpty()) {
            if (cache.size() >= MAX_CACHE_SIZE) {
                cache.entrySet().removeIf(entry -> !entry.getValue().expiresAt().isAfter(now));
                if (cache.size() >= MAX_CACHE_SIZE) {
                    cache.clear();
                }
            }
            cache.put(trimmedRouteId, new CachedStations(stations, now.plus(CACHE_TTL)));
        }

        return toResponseDto(route, stations);
    }

    private List<BusRouteStationResponseDto.StationInfo> fetchRouteStations(String routeId) {
        try {
            String encodedKey = encodeServiceKey(serviceKey);
            String encodedRouteId = URLEncoder.encode(routeId, StandardCharsets.UTF_8);

            URI uri = UriComponentsBuilder.fromUriString(stationUrl)
                    .queryParam("ServiceKey", encodedKey)
                    .queryParam("busRouteId", encodedRouteId)
                    .queryParam("resultType", "json")
                    .build(true)
                    .toUri();

            // ** [서울특별시_노선정보조회 서비스] API 호출 **
            ExternalApiCallCounter.record("SEOUL_BUS", "route-stations");
            BusRouteStationApiResponseDto response = restTemplate.getForObject(uri, BusRouteStationApiResponseDto.class);

            if (response != null && response.getMsgHeader() != null) {
                String headerCd = response.getMsgHeader().getHeaderCd();
                if (headerCd != null && !headerCd.isBlank()
                        && !"0".equals(headerCd) && !"4".equals(headerCd)) {
                    log.warn("노선 ID {} 정류장 목록 조회 실패 - headerCd={}, headerMsg={}",
                            routeId, headerCd, response.getMsgHeader().getHeaderMsg());
                    throw new GlobalException(ErrorCode.INTERNAL_SERVER_ERROR, "노선 정류장 정보를 가져오는데 실패했습니다.");
                }
            }

            if (response == null || response.getMsgBody() == null
                    || response.getMsgBody().getItemList() == null
                    || response.getMsgBody().getItemList().isEmpty()) {
                return List.of();
            }

            List<BusRouteStationResponseDto.StationInfo> stations = new ArrayList<>();
            for (BusRouteStationApiResponseDto.ItemList item : response.getMsgBody().getItemList()) {
                Integer seq = parsePositiveInt(item.getSeq());
                if (seq == null) {
                    log.warn("노선 ID {} 정류장 순번 파싱 실패로 항목을 건너뜁니다. stationNm={}", routeId, item.getStationNm());
                    continue;
                }
                stations.add(BusRouteStationResponseDto.StationInfo.builder()
                        .seq(seq)
                        .stationId(normalizeBlankToNull(item.getStation()))
                        .stationNm(normalizeBlankToNull(item.getStationNm()))
                        .arsId(normalizeBlankToNull(item.getArsId()))
                        .gpsX(parseCoordinate(item.getGpsX()))
                        .gpsY(parseCoordinate(item.getGpsY()))
                        .transYn("Y".equalsIgnoreCase(trimToEmpty(item.getTransYn())) ? "Y" : "N")
                        .direction(normalizeBlankToNull(item.getDirection()))
                        .build());
            }

            stations.sort(Comparator.comparingInt(BusRouteStationResponseDto.StationInfo::getSeq));
            return List.copyOf(stations);

        } catch (GlobalException e) {
            throw e;
        } catch (Exception e) {
            log.error("노선 ID {} 경유 정류장 조회 중 에러 발생: {}", routeId, e.getClass().getSimpleName());
            throw new GlobalException(ErrorCode.INTERNAL_SERVER_ERROR, "노선 정류장 정보를 가져오는데 실패했습니다.");
        }
    }

    private BusRouteStationResponseDto toResponseDto(
            SeoulBusRoute route,
            List<BusRouteStationResponseDto.StationInfo> stations) {
        Integer turnaroundSeq = route.getTurnaroundSeq();
        if (turnaroundSeq == null) {
            turnaroundSeq = stations.stream()
                    .filter(station -> "Y".equals(station.getTransYn()))
                    .map(BusRouteStationResponseDto.StationInfo::getSeq)
                    .findFirst()
                    .orElse(null);
        }

        return BusRouteStationResponseDto.builder()
                .routeId(route.getRouteId())
                .routeNm(route.getRouteNm())
                .turnaroundSeq(turnaroundSeq)
                .stations(stations)
                .build();
    }

    private static String encodeServiceKey(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) {
            throw new GlobalException(ErrorCode.INTERNAL_SERVER_ERROR, "서울 버스 API 인증키가 설정되지 않았습니다.");
        }
        String trimmed = rawKey.trim();
        return trimmed.contains("%") ? trimmed : URLEncoder.encode(trimmed, StandardCharsets.UTF_8);
    }

    private static Integer parsePositiveInt(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            int parsed = Integer.parseInt(value.trim());
            return parsed > 0 ? parsed : null;
        } catch (NumberFormatException e) {
            return null;
        }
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

    private static String normalizeBlankToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String trimToEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    private record CachedStations(List<BusRouteStationResponseDto.StationInfo> stations, Instant expiresAt) {
    }
}
