package com.OnETA.service;

import com.OnETA.entity.*;
import com.OnETA.repository.*;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static org.mockito.Mockito.*;

class DepotNotificationServiceRegressionTest {
    @Test
    void depotSuccessRetainsItsOwnPayloadAndOneTimeCompletion() {
        Fixture f = fixture();
        f.service.triggerDepotDeparture("route", BusDirection.TURNAROUND, "vehicle");
        verify(f.fcm).sendPushMessage(eq("token"), eq("차고지를 출발"),
                eq("[강남역 방면] 144번 버스가 방금 차고지를 출발했어요!"),
                any(), eq(Map.of("user_bus_id", "7")));
        verify(f.notification).markSent();
        verify(f.notification).disableNotification();
    }

    @Test
    void depotFailureRetainsExistingDisablePolicy() {
        Fixture f = fixture();
        doThrow(new FcmPushException("UNAVAILABLE", "temporary", false, null))
                .when(f.fcm).sendPushMessage(any(), any(), any(), any(), any());
        f.service.triggerDepotDeparture("route", BusDirection.TURNAROUND, "vehicle");
        verify(f.notification).markFailed("UNAVAILABLE", "temporary");
        verify(f.notification).disableNotification();
        verify(f.notification, never()).markSent();
    }

    private Fixture fixture() {
        var fcm = mock(FcmPushService.class);
        var depotRepo = mock(DepotNotificationRepository.class);
        var user = mock(User.class);
        var bus = mock(UserBus.class);
        var notification = mock(DepotNotification.class);
        var token = mock(UserDeviceToken.class);
        when(user.getEmail()).thenReturn("test@example.com");
        when(user.getDeviceTokens()).thenReturn(List.of(token));
        when(token.getDeviceToken()).thenReturn("token");
        when(bus.getUser()).thenReturn(user);
        when(bus.getId()).thenReturn(7L);
        when(bus.getBusNumber()).thenReturn("144");
        when(bus.getDirectionName()).thenReturn("강남역 방면");
        when(notification.getUserBus()).thenReturn(bus);
        when(depotRepo.findByUserBus_RouteIdAndUserBus_DirectionAndActiveTrue("route", BusDirection.TURNAROUND))
                .thenReturn(List.of(notification));
        var service = new DepotNotificationService(fcm, mock(UserRepository.class), mock(UserBusRepository.class),
                depotRepo, mock(SeoulBusRouteRepository.class), mock(UserDeviceTokenRepository.class));
        return new Fixture(service, fcm, notification);
    }
    private record Fixture(DepotNotificationService service, FcmPushService fcm, DepotNotification notification) {}
}
