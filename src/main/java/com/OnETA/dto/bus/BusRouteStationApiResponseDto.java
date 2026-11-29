package com.OnETA.dto.bus;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Getter;
import lombok.Setter;
import java.util.List;

// 외부 API 응답 파싱용 DTO, 서울특별시_노선정보조회 서비스 (getStaionByRoute) JSON 응답 매핑
@Getter
@Setter
@JsonIgnoreProperties(ignoreUnknown = true)
public class BusRouteStationApiResponseDto {
    private MsgHeader msgHeader;
    private MsgBody msgBody;

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class MsgHeader {
        private String headerCd;
        private String headerMsg;
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class MsgBody {
        private List<ItemList> itemList;
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class ItemList {
        private String busRouteId; // 노선 ID
        private String busRouteNm; // 노선 번호
        private String seq;        // 정류장 순번
        private String station;    // 정류장 고유 ID
        private String stationNm;  // 정류장 이름
        private String arsId;      // 정류장 번호 (ARS ID)
        private String gpsX;       // 경도 (WGS84)
        private String gpsY;       // 위도 (WGS84)
        private String direction;  // 진행 방면
        private String transYn;    // 회차지 여부 (Y: 회차지, N: 일반)
    }
}