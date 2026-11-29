package com.OnETA.dto.bus;

import lombok.Builder;
import lombok.Getter;

import java.util.List;

// 특정 노선의 경유 정류장 목록 및 좌표 응답 DTO
@Getter
@Builder
public class BusRouteStationResponseDto {

    private String routeId;
    private String routeNm;
    private Integer turnaroundSeq;
    private List<StationInfo> stations;

    @Getter
    @Builder
    public static class StationInfo {
        private int seq;           // 정류장 순번
        private String stationId;  // 정류장 고유 ID
        private String stationNm;  // 정류장 이름
        private String arsId;      // 정류장 번호 (가상정류장 등 미제공 시 null)
        private Double gpsX;       // 경도 (WGS84)
        private Double gpsY;       // 위도 (WGS84)
        private String transYn;    // 회차지 여부 ("Y" / "N")
        private String direction;  // 진행 방면
    }
}
