package com.OnETA.service;

import com.OnETA.common.exception.GlobalException;
import com.OnETA.dto.NotificationDto;
import com.OnETA.entity.*;
import com.OnETA.repository.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;

import java.time.LocalTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class NotificationServiceTest {
    @org.junit.jupiter.api.BeforeEach
    void lockLookup() {
        when(users.findForNotificationByEmail(anyString()))
                .thenAnswer(invocation -> users.findByEmail(invocation.getArgument(0)));
        when(transit.readSavedRoute("{}")).thenReturn(com.OnETA.dto.TransitDto.RouteOptionResponse.builder()
                .segments(List.of(com.OnETA.dto.TransitDto.RouteSegment.builder()
                        .transitType("BUS").transitName("603").build())).build());
    }

    private final ArrivalNotificationRepository arrivals = mock(ArrivalNotificationRepository.class);
    private final NotificationRepository notifications = mock(NotificationRepository.class);
    private final NotificationDeliveryRepository deliveries = mock(NotificationDeliveryRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final User user = mock(User.class);
    private final TransitApiService transit = mock(TransitApiService.class);
    private final TransitScheduleService schedules = mock(TransitScheduleService.class);
    private final NotificationService service = new NotificationService(arrivals,
            notifications, users, new RepeatDaysService(), transit, deliveries, schedules);

    @Test
    void outsideNightHoursRejectsNormalCreateBeforeSaving() {
        var request = request(NotificationScheduleType.NORMAL);
        request.setTargetArrivalTime(LocalTime.of(14, 15));
        doThrow(new GlobalException(com.OnETA.common.error.ErrorCode.TRANSIT_NIGHT_BUS_OUTSIDE_HOURS))
                .when(schedules).validateNormalOperatingTime("{}", LocalTime.of(14, 15), 0);
        assertThatThrownBy(() -> service.createArrivalNotification("test@example.com", request))
                .isInstanceOfSatisfying(GlobalException.class, e -> assertThat(e.getErrorCode())
                        .isEqualTo(com.OnETA.common.error.ErrorCode.TRANSIT_NIGHT_BUS_OUTSIDE_HOURS));
        verify(arrivals, never()).save(any());
    }

    @Test
    void ordinaryBusOutsideHoursAlsoRejectsBeforeSaving() {
        var request = request(NotificationScheduleType.NORMAL);
        request.setTargetArrivalTime(LocalTime.of(1, 0));
        doThrow(new GlobalException(com.OnETA.common.error.ErrorCode.TRANSIT_NORMAL_OUTSIDE_HOURS))
                .when(schedules).validateNormalOperatingTime("{}", LocalTime.of(1, 0), 0);
        assertThatThrownBy(() -> service.createArrivalNotification("test@example.com", request))
                .isInstanceOf(GlobalException.class);
        verify(arrivals, never()).save(any());
    }

    @Test
    void reactivationDoesNotFailWhenBusTimetableApiIsUnavailable() {
        when(user.getId()).thenReturn(1L);
        when(users.findByEmail("test@example.com")).thenReturn(Optional.of(user));
        var notification = new ArrivalNotification(user, "경로", List.of(10), 0,
                LocalTime.of(1, 0), "{}", NotificationScheduleType.NORMAL);
        notification.toggleActive(false);
        when(arrivals.findById(1L)).thenReturn(Optional.of(notification));
        // Previously T012 stopped existing schedules from being switched on.
        doThrow(new GlobalException(com.OnETA.common.error.ErrorCode.TRANSIT_NORMAL_HOURS_UNVERIFIED))
                .when(schedules).validateNormalOperatingTime("{}", LocalTime.of(1, 0), 0);
        var request = new NotificationDto.ToggleStatusRequest();
        request.setIsActive(true);
        assertThatCode(() -> service.toggleStatus("test@example.com", 1L, request))
                .doesNotThrowAnyException();
        assertThat(notification.getIsActive()).isTrue();
        verify(schedules, never()).validateNormalOperatingTime(anyString(), any(), any());
        request.setIsActive(false);
        service.toggleStatus("test@example.com", 1L, request);
        assertThat(notification.getIsActive()).isFalse();
    }

    @Test
    void editingCompletedOneTimeScheduleCreatesNewRevisionAndReactivatesIt() {
        when(user.getId()).thenReturn(36L);
        when(users.findByEmail("test@example.com")).thenReturn(Optional.of(user));
        var notification = new ArrivalNotification(user, "회사", List.of(3), 0,
                LocalTime.of(15, 10), "{}", NotificationScheduleType.NORMAL);
        org.springframework.test.util.ReflectionTestUtils.setField(notification, "id", 185L);
        notification.updateLastSentDate(java.time.LocalDate.of(2026, 10, 28));
        notification.completeOneTimeNotification();
        when(arrivals.findById(185L)).thenReturn(Optional.of(notification));

        var request = new NotificationDto.UpdateArrivalRequest();
        request.setTargetArrivalTime(LocalTime.of(17, 10));
        service.updateArrivalNotification("test@example.com", 185L, request);

        assertThat(notification.getIsActive()).isTrue();
        assertThat(notification.getScheduleRevision()).isEqualTo(1L);
        assertThat(notification.getLastSentRevision()).isZero();
        assertThat(notification.getLastSentDate()).isEqualTo(java.time.LocalDate.of(2026, 10, 28));
        verify(deliveries).expireSupersededDeliveries(185L, 1L);
        verify(deliveries, never()).delete(any());
    }

    @Test
    void savingIdenticalSettingsDoesNotBumpRevisionOrResend() {
        when(user.getId()).thenReturn(36L);
        when(users.findByEmail("test@example.com")).thenReturn(Optional.of(user));
        var notification = new ArrivalNotification(user, "회사", List.of(3), 0,
                LocalTime.of(15, 10), "{}", NotificationScheduleType.NORMAL);
        org.springframework.test.util.ReflectionTestUtils.setField(notification, "id", 185L);
        notification.updateLastSentDate(java.time.LocalDate.of(2026, 10, 28));
        notification.completeOneTimeNotification();
        when(arrivals.findById(185L)).thenReturn(Optional.of(notification));

        var request = new NotificationDto.UpdateArrivalRequest();
        request.setRouteName("회사");
        request.setTargetArrivalTime(LocalTime.of(15, 10));
        request.setRouteDetails("{}");
        request.setReminderOffsetMinutes(List.of(3, 3));
        request.setRepeatDays(List.of());
        service.updateArrivalNotification("test@example.com", 185L, request);

        assertThat(notification.getScheduleRevision()).isZero();
        assertThat(notification.getIsActive()).isFalse();
        verify(deliveries, never()).expireSupersededDeliveries(any(), anyLong());
    }

    @Test
    void editingManuallyDisabledScheduleDoesNotEnableIt() {
        when(user.getId()).thenReturn(36L);
        when(users.findByEmail("test@example.com")).thenReturn(Optional.of(user));
        var notification = new ArrivalNotification(user, "회사", List.of(3), 0,
                LocalTime.of(15, 10), "{}", NotificationScheduleType.NORMAL);
        org.springframework.test.util.ReflectionTestUtils.setField(notification, "id", 185L);
        notification.toggleActive(false);
        when(arrivals.findById(185L)).thenReturn(Optional.of(notification));

        var request = new NotificationDto.UpdateArrivalRequest();
        request.setTargetArrivalTime(LocalTime.of(17, 10));
        service.updateArrivalNotification("test@example.com", 185L, request);

        assertThat(notification.getScheduleRevision()).isEqualTo(1L);
        assertThat(notification.getIsActive()).isFalse();
    }

    @Test
    void turningScheduleBackOnAllowsAnotherAttemptWithoutRepeatedToggleBumps() {
        when(user.getId()).thenReturn(36L);
        when(users.findByEmail("test@example.com")).thenReturn(Optional.of(user));
        var notification = new ArrivalNotification(user, "회사", List.of(3), 0,
                LocalTime.of(15, 10), "{}", NotificationScheduleType.NORMAL);
        org.springframework.test.util.ReflectionTestUtils.setField(notification, "id", 185L);
        notification.toggleActive(false);
        notification.updateLastSentDate(java.time.LocalDate.of(2026, 10, 28));
        when(arrivals.findById(185L)).thenReturn(Optional.of(notification));

        var request = new NotificationDto.ToggleStatusRequest();
        request.setIsActive(true);
        service.toggleStatus("test@example.com", 185L, request);
        service.toggleStatus("test@example.com", 185L, request);

        assertThat(notification.getIsActive()).isTrue();
        assertThat(notification.getScheduleRevision()).isEqualTo(1L);
        verify(deliveries, times(1)).expireSupersededDeliveries(185L, 1L);
    }

    @Test
    void equivalentRouteJsonMustNotReactivateCompletedSchedule() {
        when(user.getId()).thenReturn(36L);
        when(users.findByEmail("test@example.com")).thenReturn(Optional.of(user));
        String original = "{\"routeId\":\"R42\",\"segments\":[]}";
        String reformatted = "{ \"segments\": [ ], \"routeId\": \"R42\" }";
        var notification = new ArrivalNotification(user, "회사", List.of(3), 0,
                LocalTime.of(15, 10), original, NotificationScheduleType.NORMAL);
        org.springframework.test.util.ReflectionTestUtils.setField(notification, "id", 185L);
        notification.updateLastSentDate(java.time.LocalDate.of(2026, 10, 28));
        notification.completeOneTimeNotification();
        when(arrivals.findById(185L)).thenReturn(Optional.of(notification));
        when(transit.readSavedRoute(reformatted)).thenReturn(
                com.OnETA.dto.TransitDto.RouteOptionResponse.builder()
                        .routeId("R42")
                        .segments(List.of(com.OnETA.dto.TransitDto.RouteSegment.builder()
                                .transitType("BUS").transitName("603").build()))
                        .build());

        var request = new NotificationDto.UpdateArrivalRequest();
        request.setRouteDetails(reformatted);
        service.updateArrivalNotification("test@example.com", 185L, request);

        assertThat(notification.getScheduleRevision()).isZero();
        assertThat(notification.getIsActive()).isFalse();
        verify(deliveries, never()).expireSupersededDeliveries(any(), anyLong());
    }

    @Test
    void legacyManuallyDisabledScheduleWithSentHistoryStaysDisabledOnEdit() {
        when(user.getId()).thenReturn(36L);
        when(users.findByEmail("test@example.com")).thenReturn(Optional.of(user));
        var notification = new ArrivalNotification(user, "회사", List.of(3), 0,
                LocalTime.of(15, 10), "{}", NotificationScheduleType.NORMAL);
        org.springframework.test.util.ReflectionTestUtils.setField(notification, "id", 185L);
        notification.updateLastSentDate(java.time.LocalDate.of(2026, 10, 28));
        notification.toggleActive(false);
        when(arrivals.findById(185L)).thenReturn(Optional.of(notification));

        var request = new NotificationDto.UpdateArrivalRequest();
        request.setTargetArrivalTime(LocalTime.of(16, 30));
        service.updateArrivalNotification("test@example.com", 185L, request);

        assertThat(notification.getScheduleRevision()).isEqualTo(1);
        assertThat(notification.getIsActive()).isFalse();
        verify(deliveries).expireSupersededDeliveries(185L, 1L);
    }

    @Test
    void editingTransitOnlyReminderCreatesRevisionAndPreservesSnapshot() {
        when(user.getId()).thenReturn(36L);
        when(users.findByEmail("test@example.com")).thenReturn(Optional.of(user));
        var notification = new ArrivalNotification(user, "막차", List.of(3), 0,
                null, "{}", NotificationScheduleType.LAST_TRANSIT);
        org.springframework.test.util.ReflectionTestUtils.setField(notification, "id", 185L);
        when(arrivals.findById(185L)).thenReturn(Optional.of(notification));

        var request = new NotificationDto.UpdateArrivalRequest();
        request.setReminderOffsetMinutes(List.of(5));
        service.updateArrivalNotification("test@example.com", 185L, request);

        assertThat(notification.getScheduleRevision()).isEqualTo(1L);
        assertThat(notification.getReminderOffsetMinutesList()).containsExactly(5);
        verify(deliveries).expireSupersededDeliveries(185L, 1L);
        verify(schedules).rescheduleReminderSnapshots(notification);
        verify(notifications, never()).deleteScheduleSnapshotsForUpdateByIds(anyList());
    }

    @Test
    void reactivatingTransitAdvancesRevisionOnlyOnce() {
        when(user.getId()).thenReturn(36L);
        when(users.findByEmail("test@example.com")).thenReturn(Optional.of(user));
        var notification = new ArrivalNotification(user, "막차 알림", List.of(5), 0,
                null, "{}", NotificationScheduleType.LAST_TRANSIT);
        org.springframework.test.util.ReflectionTestUtils.setField(notification, "id", 185L);
        notification.completeOneTimeNotification();
        when(arrivals.findById(185L)).thenReturn(Optional.of(notification));
        var request = new NotificationDto.ToggleStatusRequest();
        request.setIsActive(true);
        service.toggleStatus("test@example.com", 185L, request);
        service.toggleStatus("test@example.com", 185L, request);
        assertThat(notification.getScheduleRevision()).isEqualTo(1L);
        assertThat(notification.getIsActive()).isTrue();
        verify(schedules, times(1)).rescheduleReminderSnapshots(notification);
        verify(deliveries, times(1)).expireSupersededDeliveries(185L, 1L);
    }

    @Test
    void arrivalTimeOnlyUpdateChecksSavedNightRouteAndLeavesOldTimeOnRejection() {
        when(user.getId()).thenReturn(1L);
        when(users.findByEmail("test@example.com")).thenReturn(Optional.of(user));
        var notification = new ArrivalNotification(user, "심야 경로", List.of(10), 0,
                LocalTime.of(2, 0), "{}", NotificationScheduleType.NORMAL);
        when(arrivals.findById(1L)).thenReturn(Optional.of(notification));
        var update = new NotificationDto.UpdateArrivalRequest();
        update.setTargetArrivalTime(LocalTime.of(14, 15));
        doThrow(new GlobalException(com.OnETA.common.error.ErrorCode.TRANSIT_NIGHT_BUS_OUTSIDE_HOURS))
                .when(schedules).validateNormalOperatingTime("{}", LocalTime.of(14, 15), 0);
        assertThatThrownBy(() -> service.updateArrivalNotification("test@example.com", 1L, update))
                .isInstanceOf(GlobalException.class);
        assertThat(notification.getTargetArrivalTime()).isEqualTo(LocalTime.of(2, 0));
        // Changing to an operating time can proceed using the same saved route.
        update.setTargetArrivalTime(LocalTime.of(3, 0));
        service.updateArrivalNotification("test@example.com", 1L, update);
        verify(schedules).validateNormalOperatingTime("{}", LocalTime.of(3, 0), 0);
        assertThat(notification.getTargetArrivalTime()).isEqualTo(LocalTime.of(3, 0));
    }

    @Test
    void routeOnlyUpdateChecksExistingArrivalTimeBeforeReplacingRoute() {
        when(user.getId()).thenReturn(1L);
        when(users.findByEmail("test@example.com")).thenReturn(Optional.of(user));
        var notification = new ArrivalNotification(user, "경로", List.of(10), 0,
                LocalTime.of(14, 15), "old", NotificationScheduleType.NORMAL);
        when(arrivals.findById(1L)).thenReturn(Optional.of(notification));
        var newRoute = transit.readSavedRoute("{}");
        when(transit.readSavedRoute("new")).thenReturn(newRoute);
        var update = new NotificationDto.UpdateArrivalRequest();
        update.setRouteDetails("new");
        doThrow(new GlobalException(com.OnETA.common.error.ErrorCode.TRANSIT_NIGHT_BUS_OUTSIDE_HOURS))
                .when(schedules).validateNormalOperatingTime("new", LocalTime.of(14, 15), 0);
        assertThatThrownBy(() -> service.updateArrivalNotification("test@example.com", 1L, update))
                .isInstanceOf(GlobalException.class);
        assertThat(notification.getRouteDetails()).isEqualTo("old");
    }

    @ParameterizedTest
    @EnumSource(value = NotificationScheduleType.class, names = {"FIRST_TRANSIT", "LAST_TRANSIT"})
    void savesKakaoTransitWithoutLiveTimetableValidation(NotificationScheduleType type) {
        var route = com.OnETA.dto.TransitDto.RouteOptionResponse.builder()
                .provider("KAKAO").routeId("KAKAO_test")
                .segments(List.of(com.OnETA.dto.TransitDto.RouteSegment.builder()
                        .transitType("BUS").transitName("273").build()))
                .build();
        when(transit.readSavedRoute("{}")).thenReturn(route);
        when(user.getId()).thenReturn(1L);
        when(users.findByEmail("test@example.com")).thenReturn(Optional.of(user));
        when(arrivals.save(any())).thenAnswer(i -> i.getArgument(0));

        // Even if a live timetable check would currently fail, registration must not call it.
        doThrow(new GlobalException(com.OnETA.common.error.ErrorCode.TRANSIT_SCHEDULE_UNSUPPORTED))
                .when(transit).validateSeoulSchedule(any());

        service.createArrivalNotification("test@example.com", request(type));

        verify(transit, never()).validateSeoulSchedule(any());
        verify(arrivals).save(any());

        var notification = new ArrivalNotification(user, "경로", List.of(10), 0,
                LocalTime.of(9, 0), "{}", NotificationScheduleType.NORMAL);
        org.springframework.test.util.ReflectionTestUtils.setField(notification, "id", 1L);
        when(arrivals.findById(1L)).thenReturn(Optional.of(notification));
        var update = new NotificationDto.UpdateArrivalRequest();
        update.setScheduleType(type);

        service.updateArrivalNotification("test@example.com", 1L, update);

        verify(transit, never()).validateSeoulSchedule(any());
        assertThat(notification.getScheduleType()).isEqualTo(type);
        assertThat(notification.getTargetArrivalTime()).isNull();
    }

    @ParameterizedTest
    @EnumSource(value = NotificationScheduleType.class, names = {"FIRST_TRANSIT", "LAST_TRANSIT"})
    void rejectsNightOnlyRouteForFirstAndLastSave(NotificationScheduleType type) {
        var route = com.OnETA.dto.TransitDto.RouteOptionResponse.builder()
                .provider("ODSAY").routeId("NIGHT_test")
                .segments(List.of(
                        com.OnETA.dto.TransitDto.RouteSegment.builder()
                                .transitType("WALK").durationMinutes(3).build(),
                        com.OnETA.dto.TransitDto.RouteSegment.builder()
                                .transitType("BUS").transitName("N62").nightBus(true).durationMinutes(25).build(),
                        com.OnETA.dto.TransitDto.RouteSegment.builder()
                                .transitType("WALK").durationMinutes(3).build()))
                .build();
        when(transit.readSavedRoute("{}")).thenReturn(route);
        when(users.findByEmail("test@example.com")).thenReturn(Optional.of(user));

        assertThatThrownBy(() -> service.createArrivalNotification("test@example.com", request(type)))
                .isInstanceOfSatisfying(GlobalException.class, e -> assertThat(e.getErrorCode())
                        .isEqualTo(com.OnETA.common.error.ErrorCode.TRANSIT_NIGHT_ONLY_ROUTE));
        verify(arrivals, never()).save(any());
    }

    @Test
    void transitCreatePinsDepartureCarriedInExistingRouteDetails() {
        when(users.findByEmail("test@example.com")).thenReturn(Optional.of(user));
        when(arrivals.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        var selected = java.time.OffsetDateTime.parse("2026-10-09T00:10:00+09:00");
        var route = com.OnETA.dto.TransitDto.RouteOptionResponse.builder()
                .routeId("KAKAO_overnight").provider("KAKAO").selectedDepartureAt(selected)
                .totalDurationMinutes(32)
                .segments(List.of(com.OnETA.dto.TransitDto.RouteSegment.builder()
                        .transitType("SUBWAY").transitName("2호선").durationMinutes(32).build()))
                .build();
        when(transit.readSavedRoute("{}")).thenReturn(route);

        service.createArrivalNotification("test@example.com", request(NotificationScheduleType.LAST_TRANSIT));

        verify(schedules).pinSelectedDeparture(any(ArrivalNotification.class), eq(selected),
                eq(java.time.ZoneId.of("Asia/Seoul")));
    }

    @Test
    void routeResetPinsTheNewDepartureWithoutAnyFrontendRequestField() {
        when(user.getId()).thenReturn(1L);
        when(users.findByEmail("test@example.com")).thenReturn(Optional.of(user));
        var notification = new ArrivalNotification(user, "막차 알림", List.of(10), 0,
                null, "old", NotificationScheduleType.LAST_TRANSIT);
        org.springframework.test.util.ReflectionTestUtils.setField(notification, "id", 17L);
        when(arrivals.findById(17L)).thenReturn(Optional.of(notification));
        var selected = java.time.OffsetDateTime.parse("2026-10-09T00:10:00+09:00");
        var route = com.OnETA.dto.TransitDto.RouteOptionResponse.builder()
                .routeId("KAKAO_overnight").provider("KAKAO").selectedDepartureAt(selected)
                .totalDurationMinutes(32)
                .segments(List.of(com.OnETA.dto.TransitDto.RouteSegment.builder()
                        .transitType("SUBWAY").transitName("2호선").durationMinutes(32).build()))
                .build();
        when(transit.readSavedRoute("new")).thenReturn(route);
        when(transit.readSavedRoute("old")).thenReturn(com.OnETA.dto.TransitDto.RouteOptionResponse.builder()
                .routeId("old").totalDurationMinutes(32)
                .segments(List.of(com.OnETA.dto.TransitDto.RouteSegment.builder()
                        .transitType("SUBWAY").transitName("2호선").durationMinutes(32).build())).build());
        var patch = new NotificationDto.UpdateArrivalRequest();
        patch.setRouteDetails("new");

        service.updateArrivalNotification("test@example.com", 17L, patch);

        verify(schedules).pinSelectedDeparture(eq(notification), eq(selected),
                eq(java.time.ZoneId.of("Asia/Seoul")));
        var order = inOrder(notifications, schedules);
        order.verify(notifications).deleteScheduleSnapshotsForUpdateByIds(List.of(17L));
        order.verify(schedules).pinSelectedDeparture(eq(notification), eq(selected), any());
        verify(notifications, never()).deleteScheduleSnapshotsByIds(anyList());
    }

    @Test
    void normalNotificationStillAllowsNightBusRoute() {
        var route = com.OnETA.dto.TransitDto.RouteOptionResponse.builder()
                .provider("SEOUL_NIGHT").routeId("NIGHT_test")
                .segments(List.of(com.OnETA.dto.TransitDto.RouteSegment.builder()
                        .transitType("BUS").transitName("N62").nightBus(true).durationMinutes(25).build())).build();
        when(transit.readSavedRoute("{}")).thenReturn(route);
        when(user.getId()).thenReturn(1L);
        when(users.findByEmail("test@example.com")).thenReturn(Optional.of(user));
        when(arrivals.save(any())).thenAnswer(i -> i.getArgument(0));
        var request = request(NotificationScheduleType.NORMAL);
        request.setTargetArrivalTime(LocalTime.of(9, 0));
        service.createArrivalNotification("test@example.com", request);
        verify(arrivals).save(any());
        verify(transit, never()).validateSeoulSchedule(any());
    }

    @Test
    void resettingExistingLastToNightOnlyRouteIsRejectedWithT008() {
        when(user.getId()).thenReturn(1L);
        when(users.findByEmail("test@example.com")).thenReturn(Optional.of(user));
        var notification = new ArrivalNotification(user, "막차 알림", List.of(10), 0,
                null, "old", NotificationScheduleType.LAST_TRANSIT);
        org.springframework.test.util.ReflectionTestUtils.setField(notification, "id", 19L);
        when(arrivals.findById(19L)).thenReturn(Optional.of(notification));
        when(transit.readSavedRoute("newN51")).thenReturn(com.OnETA.dto.TransitDto.RouteOptionResponse.builder()
                .routeId("SEOUL_NIGHT_51")
                .segments(List.of(com.OnETA.dto.TransitDto.RouteSegment.builder()
                        .transitType("BUS").transitName("N51").nightBus(true).build()))
                .build());
        var request = new NotificationDto.UpdateArrivalRequest();
        request.setRouteDetails("newN51");

        assertThatThrownBy(() -> service.updateArrivalNotification("test@example.com", 19L, request))
                .isInstanceOfSatisfying(GlobalException.class, e -> assertThat(e.getErrorCode())
                        .isEqualTo(com.OnETA.common.error.ErrorCode.TRANSIT_NIGHT_ONLY_ROUTE));
        assertThat(notification.getRouteDetails()).isEqualTo("old");
        verify(notifications, never()).deleteScheduleSnapshotsByIds(anyList());
    }

    @Test
    void rejectsMalformedTransitRouteBeforeSave() {
        doThrow(new GlobalException(com.OnETA.common.error.ErrorCode.INVALID_INPUT_VALUE))
                .when(transit).readSavedRoute("bad-route");
        when(users.findByEmail("test@example.com")).thenReturn(Optional.of(user));

        var request = request(NotificationScheduleType.FIRST_TRANSIT);
        request.setRouteDetails("bad-route");

        assertThatThrownBy(() -> service.createArrivalNotification("test@example.com", request))
                .isInstanceOfSatisfying(GlobalException.class, e -> assertThat(e.getErrorCode())
                        .isEqualTo(com.OnETA.common.error.ErrorCode.INVALID_INPUT_VALUE));
        verify(arrivals, never()).save(any());
        verify(transit, never()).validateSeoulSchedule(any());
    }

    private NotificationDto.CreateArrivalRequest request(NotificationScheduleType type) {
        NotificationDto.CreateArrivalRequest request = new NotificationDto.CreateArrivalRequest();
        request.setRouteName("테스트 경로");
        request.setRouteDetails("{}");
        request.setReminderOffsetMinutes(List.of(10));
        request.setScheduleType(type);
        return request;
    }

    @ParameterizedTest
    @EnumSource(value = NotificationScheduleType.class, names = {"FIRST_TRANSIT", "LAST_TRANSIT"})
    void createsScheduledTransitWithoutTargetArrivalTime(NotificationScheduleType type) {
        when(users.findByEmail("test@example.com")).thenReturn(Optional.of(user));
        when(arrivals.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        var request = request(type);
        request.setRepeatDays(List.of("MON", "FRI"));
        service.createArrivalNotification("test@example.com", request);
        ArgumentCaptor<ArrivalNotification> saved = ArgumentCaptor.forClass(ArrivalNotification.class);
        verify(arrivals).save(saved.capture());
        assertThat(saved.getValue().getTargetArrivalTime()).isNull();
        assertThat(saved.getValue().getScheduleType()).isEqualTo(type);
        assertThat(saved.getValue().getRepeatDays()).isZero();
    }

    @Test
    void normalAndDefaultTypeRequireTargetArrivalTime() {
        assertThatThrownBy(() -> service.createArrivalNotification("test@example.com", request(null)))
                .isInstanceOf(GlobalException.class).hasMessageContaining("목표 도착시간");
        assertThatThrownBy(() -> service.createArrivalNotification("test@example.com", request(NotificationScheduleType.NORMAL)))
                .isInstanceOf(GlobalException.class);
        verifyNoInteractions(arrivals);
    }

    @Test
    void normalCreationPreservesArrivalTimeAndDefaultsType() {
        when(users.findByEmail("test@example.com")).thenReturn(Optional.of(user));
        when(arrivals.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        var request = request(null);
        request.setTargetArrivalTime(LocalTime.of(9, 0));
        request.setRepeatDays(List.of("MON", "FRI"));
        service.createArrivalNotification("test@example.com", request);
        ArgumentCaptor<ArrivalNotification> saved = ArgumentCaptor.forClass(ArrivalNotification.class);
        verify(arrivals).save(saved.capture());
        assertThat(saved.getValue().getScheduleType()).isEqualTo(NotificationScheduleType.NORMAL);
        assertThat(saved.getValue().getTargetArrivalTime()).isEqualTo(LocalTime.of(9, 0));
        assertThat(saved.getValue().getRepeatDays()).isEqualTo(17);
    }

    @ParameterizedTest
    @EnumSource(value = NotificationScheduleType.class, names = {"FIRST_TRANSIT", "LAST_TRANSIT"})
    void updatesOnlyReminderOffsetsForTransitNotification(NotificationScheduleType type) {
        when(user.getId()).thenReturn(1L);
        when(users.findByEmail("test@example.com")).thenReturn(Optional.of(user));
        ArrivalNotification notification = new ArrivalNotification(
                user, "대중교통 알림", List.of(10), 0, null, "{}", type);
        org.springframework.test.util.ReflectionTestUtils.setField(notification, "id", 7L);
        when(arrivals.findById(7L)).thenReturn(Optional.of(notification));

        var update = new NotificationDto.UpdateArrivalRequest();
        update.setReminderOffsetMinutes(List.of(30, 5, 5));

        service.updateArrivalNotification("test@example.com", 7L, update);

        assertThat(notification.getReminderOffsetMinutesList()).containsExactly(5, 30);
        assertThat(notification.getScheduleType()).isEqualTo(type);
        verify(schedules).rescheduleReminderSnapshots(notification);
        verify(notifications, never()).deleteScheduleSnapshotsForUpdateByIds(anyList());
        verify(deliveries).expireSupersededDeliveries(7L, 1L);
    }

    @ParameterizedTest
    @EnumSource(value = NotificationScheduleType.class, names = {"FIRST_TRANSIT", "LAST_TRANSIT"})
    void deletesOnlySelectedTransitNotificationById(NotificationScheduleType type) {
        when(user.getId()).thenReturn(1L);
        when(users.findByEmail("test@example.com")).thenReturn(Optional.of(user));
        ArrivalNotification notification = new ArrivalNotification(
                user, "대중교통 알림", List.of(10), 0, null, "{}", type);
        org.springframework.test.util.ReflectionTestUtils.setField(notification, "id", 7L);
        when(arrivals.findById(7L)).thenReturn(Optional.of(notification));

        service.deleteTransitNotification("test@example.com", 7L);

        verify(deliveries).expireReplacedTransitDeliveries(List.of(7L));
        verify(notifications).deleteScheduleSnapshotsByIds(List.of(7L));
        verify(notifications).deleteDeliveriesByIds(List.of(7L));
        verify(notifications).deleteReminderOffsetsByIds(List.of(7L));
        verify(notifications).deleteArrivalRowsByIds(List.of(7L));
        verify(notifications).deleteRowsByIds(List.of(7L));
    }

    @Test
    void transitDeleteRejectsNormalScheduleId() {
        when(user.getId()).thenReturn(1L);
        when(users.findByEmail("test@example.com")).thenReturn(Optional.of(user));
        ArrivalNotification notification = new ArrivalNotification(
                user, "내 일정", List.of(10), 0, LocalTime.of(9, 0), "{}",
                NotificationScheduleType.NORMAL);
        org.springframework.test.util.ReflectionTestUtils.setField(notification, "id", 8L);
        when(arrivals.findById(8L)).thenReturn(Optional.of(notification));

        assertThatThrownBy(() -> service.deleteTransitNotification("test@example.com", 8L))
                .isInstanceOfSatisfying(GlobalException.class, e -> assertThat(e.getErrorCode())
                        .isEqualTo(com.OnETA.common.error.ErrorCode.INVALID_INPUT_VALUE));

        verifyNoInteractions(deliveries);
        verifyNoInteractions(notifications);
    }

    @Test
    void switchingTypesClearsUnusedTimeAndRequiresTimeWhenReturningToNormal() {
        when(user.getId()).thenReturn(1L);
        when(users.findByEmail("test@example.com")).thenReturn(Optional.of(user));
        ArrivalNotification notification = new ArrivalNotification(user, "경로", List.of(10), 31,
                LocalTime.of(9, 0), "{}", NotificationScheduleType.NORMAL);
        org.springframework.test.util.ReflectionTestUtils.setField(notification, "id", 1L);
        when(arrivals.findById(1L)).thenReturn(Optional.of(notification));
        var update = new NotificationDto.UpdateArrivalRequest();
        update.setScheduleType(NotificationScheduleType.FIRST_TRANSIT);
        service.updateArrivalNotification("test@example.com", 1L, update);
        assertThat(notification.getTargetArrivalTime()).isNull();
        assertThat(notification.getRepeatDays()).isZero();

        update.setRepeatDays(List.of("MON", "FRI"));
        service.updateArrivalNotification("test@example.com", 1L, update);
        assertThat(notification.getRepeatDays()).isZero();

        update.setScheduleType(NotificationScheduleType.NORMAL);
        assertThatThrownBy(() -> service.updateArrivalNotification("test@example.com", 1L, update))
                .isInstanceOf(GlobalException.class);
        assertThat(notification.getScheduleType()).isEqualTo(NotificationScheduleType.FIRST_TRANSIT);
        update.setTargetArrivalTime(LocalTime.of(10, 0));
        service.updateArrivalNotification("test@example.com", 1L, update);
        assertThat(notification.getTargetArrivalTime()).isEqualTo(LocalTime.of(10, 0));
        assertThat(notification.getScheduleType()).isEqualTo(NotificationScheduleType.NORMAL);
        assertThat(notification.getRepeatDays()).isEqualTo(17);
    }
}
