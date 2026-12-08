package com.OnETA.scheduler;

import com.HomeRun.scheduler.NotificationScheduler;
import com.OnETA.entity.*;
import com.OnETA.repository.ArrivalNotificationRepository;
import com.OnETA.service.*;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.*;
import java.util.List;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class FirstLastNotificationSchedulerTest {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    @Test
    void midnightDoesNotEvaluateTonightWhileSelectedPreviousLastIsFuture() {
        ArrivalNotification notification = notification(NotificationScheduleType.LAST_TRANSIT);
        TransitScheduleService schedules = mock(TransitScheduleService.class);
        LocalDate today = LocalDate.of(2026, 8, 28);
        when(schedules.hasPendingPreviousLast(eq(notification), any())).thenReturn(true);
        var delivery = mock(NotificationDeliveryService.class);
        var scheduler = scheduler(notification, schedules, delivery, "2026-08-28T00:01");
        var transit = (TransitApiService) ReflectionTestUtils.getField(scheduler, "transitApiService");
        when(transit.readSavedRoute("route")).thenReturn(com.OnETA.dto.TransitDto.RouteOptionResponse
                .builder().provider("KAKAO").build());

        scheduler.scheduleArrivalNotifications();

        verify(schedules).evaluate(eq(notification), eq(today.minusDays(1)), any(), any());
        verify(schedules, never()).evaluate(eq(notification), eq(today), any(), any());
    }

    @Test
    void kakaoOvernightLastBusUsesPreviousSelectedWeekday() {
        var n = notification(NotificationScheduleType.LAST_TRANSIT);
        var repeats = new RepeatDaysService();
        when(n.getRepeatDays()).thenReturn(repeats.toMask(List.of("THU")));
        var schedules = mock(TransitScheduleService.class);
        LocalDate serviceDay = LocalDate.of(2026, 8, 27);
        when(schedules.evaluate(eq(n), eq(serviceDay), any(), any())).thenReturn(
                new TransitScheduleService.Decision(serviceDay.plusDays(1).atTime(0, 10),
                        serviceDay.plusDays(1).atTime(0, 20), DeliveryPhase.BASE,
                        serviceDay.plusDays(1).atTime(0, 20), serviceDay.plusDays(1).atTime(0, 20), false, 30));
        var delivery = mock(NotificationDeliveryService.class);
        var scheduler = scheduler(n, schedules, delivery, "2026-08-28T00:10");
        var transit = (TransitApiService) ReflectionTestUtils.getField(scheduler, "transitApiService");
        when(transit.readSavedRoute("route")).thenReturn(com.OnETA.dto.TransitDto.RouteOptionResponse.builder().provider("KAKAO").build());
        scheduler.scheduleArrivalNotifications();
        verify(delivery).prepare(eq(n), eq(30), eq(serviceDay), any(), eq(10), any(), eq(DeliveryPhase.BASE));
        verify(schedules, never()).evaluate(eq(n), eq(serviceDay.plusDays(1)), any(), any());
    }

    @Test
    void doesNotCreateBeforeBaseAndCreatesBaseWhenDue() {
        ArrivalNotification n = notification(NotificationScheduleType.FIRST_TRANSIT);
        TransitScheduleService schedules = mock(TransitScheduleService.class);
        when(schedules.evaluate(any(), any(), any(), any())).thenReturn(
                new TransitScheduleService.Decision(LocalDateTime.of(2026, 8, 27, 5, 10),
                        LocalDateTime.of(2026, 8, 27, 5, 20), DeliveryPhase.BASE,
                        LocalDateTime.of(2026, 8, 27, 5, 20), LocalDateTime.of(2026, 8, 27, 5, 20), false, 30));
        NotificationDeliveryService delivery = mock(NotificationDeliveryService.class);
        NotificationScheduler scheduler = scheduler(n, schedules, delivery, "2026-08-27T05:09");
        scheduler.scheduleArrivalNotifications();
        verify(delivery, never()).prepare(any(), anyInt(), any(), any(), anyInt(), any(), any());

        ReflectionTestUtils.setField(scheduler, "clock", Clock.fixed(at("2026-08-27T05:10"), ZoneOffset.UTC));
        scheduler.scheduleArrivalNotifications();
        verify(delivery).prepare(eq(n), eq(30), eq(LocalDate.of(2026, 8, 27)),
                any(LocalDateTime.class), anyInt(), any(LocalDateTime.class), eq(DeliveryPhase.BASE));
    }

    @Test
    void recoveryIsCreatedImmediatelyWhenScheduledTimePassedButBoardingIsFuture() {
        ArrivalNotification n = notification(NotificationScheduleType.FIRST_TRANSIT);
        TransitScheduleService schedules = mock(TransitScheduleService.class);
        when(schedules.evaluate(any(), any(), any(), any())).thenReturn(
                new TransitScheduleService.Decision(LocalDateTime.of(2026, 8, 27, 5, 20),
                        LocalDateTime.of(2026, 8, 27, 5, 40), DeliveryPhase.RECOVERY,
                        LocalDateTime.of(2026, 8, 27, 5, 20), LocalDateTime.of(2026, 8, 27, 5, 20), true, 30));
        NotificationDeliveryService delivery = mock(NotificationDeliveryService.class);
        NotificationScheduler scheduler = scheduler(n, schedules, delivery, "2026-08-27T05:32");
        scheduler.scheduleArrivalNotifications();
        verify(delivery).prepare(eq(n), eq(30), eq(LocalDate.of(2026, 8, 27)),
                any(LocalDateTime.class), anyInt(), any(LocalDateTime.class), eq(DeliveryPhase.RECOVERY));
    }

    @Test
    void baseTransitUsesNextReminderAsRetryDeadlineAndSkipsStaleReminder() {
        ArrivalNotification n = notification(NotificationScheduleType.FIRST_TRANSIT);
        when(n.getReminderOffsetMinutes()).thenReturn(5);
        when(n.getReminderOffsetMinutesList()).thenReturn(List.of(5, 10, 30));
        TransitScheduleService schedules = mock(TransitScheduleService.class);
        when(schedules.evaluate(any(), any(), any(), any())).thenReturn(
                new TransitScheduleService.Decision(LocalDateTime.of(2026, 8, 27, 4, 50),
                        LocalDateTime.of(2026, 8, 27, 5, 20), DeliveryPhase.BASE,
                        LocalDateTime.of(2026, 8, 27, 5, 20), LocalDateTime.of(2026, 8, 27, 5, 20), false, 30));
        NotificationDeliveryService delivery = mock(NotificationDeliveryService.class);
        NotificationScheduler scheduler = scheduler(n, schedules, delivery, "2026-08-27T04:50");

        scheduler.scheduleArrivalNotifications();

        verify(delivery).prepare(eq(n), eq(30), eq(LocalDate.of(2026, 8, 27)),
                eq(toUtc(LocalDateTime.of(2026, 8, 27, 4, 50))), eq(30),
                eq(toUtc(LocalDateTime.of(2026, 8, 27, 5, 10))), eq(DeliveryPhase.BASE));

        reset(delivery);
        ReflectionTestUtils.setField(scheduler, "clock", Clock.fixed(at("2026-08-27T05:10"), ZoneOffset.UTC));
        scheduler.scheduleArrivalNotifications();

        verify(delivery).prepare(eq(n), eq(30), eq(LocalDate.of(2026, 8, 27)),
                eq(toUtc(LocalDateTime.of(2026, 8, 27, 5, 10))), eq(10),
                eq(toUtc(LocalDateTime.of(2026, 8, 27, 5, 15))), eq(DeliveryPhase.BASE));
        verify(delivery, never()).prepare(eq(n), eq(30), eq(LocalDate.of(2026, 8, 27)),
                eq(toUtc(LocalDateTime.of(2026, 8, 27, 4, 50))), eq(30),
                any(), eq(DeliveryPhase.BASE));
        verify(delivery, never()).prepare(eq(n), eq(30), eq(LocalDate.of(2026, 8, 27)),
                eq(toUtc(LocalDateTime.of(2026, 8, 27, 5, 15))), eq(5),
                any(), eq(DeliveryPhase.BASE));
    }

    @Test
    void expiredOneTimeLastRollsToNextServiceDayWithoutDeactivating() {
        ArrivalNotification n = notification(NotificationScheduleType.LAST_TRANSIT);
        TransitScheduleService schedules = mock(TransitScheduleService.class);
        LocalDate today = LocalDate.of(2026, 8, 27);
        when(schedules.evaluate(eq(n), eq(today), any(), any())).thenReturn(null);
        when(schedules.shouldAdvanceToNextServiceDay(eq(n), eq(today), any())).thenReturn(true);
        when(schedules.evaluate(eq(n), eq(today.plusDays(1)), any(), any())).thenReturn(
                new TransitScheduleService.Decision(today.plusDays(1).atTime(0, 10),
                        today.plusDays(1).atTime(0, 20), DeliveryPhase.BASE,
                        today.plusDays(1).atTime(0, 20), today.plusDays(1).atTime(0, 20), false, 30));
        NotificationDeliveryService delivery = mock(NotificationDeliveryService.class);
        NotificationScheduler scheduler = scheduler(n, schedules, delivery, "2026-08-27T23:30");

        scheduler.scheduleArrivalNotifications();

        verify(schedules).evaluate(eq(n), eq(today.plusDays(1)), any(), any());
        verify(n, never()).completeOneTimeNotification();
        verify(schedulerRepository(scheduler), never()).save(n);
    }

    @Test
    void firstRecoveryInProgressDoesNotRollForwardOrDeactivate() {
        ArrivalNotification n = notification(NotificationScheduleType.FIRST_TRANSIT);
        TransitScheduleService schedules = mock(TransitScheduleService.class);
        LocalDate today = LocalDate.of(2026, 8, 27);
        when(schedules.evaluate(eq(n), eq(today), any(), any())).thenReturn(null);
        when(schedules.shouldAdvanceToNextServiceDay(eq(n), eq(today), any())).thenReturn(false);
        NotificationDeliveryService delivery = mock(NotificationDeliveryService.class);
        NotificationScheduler scheduler = scheduler(n, schedules, delivery, "2026-08-27T05:32");

        scheduler.scheduleArrivalNotifications();

        verify(schedules, never()).evaluate(eq(n), eq(today.plusDays(1)), any(), any());
        verify(n, never()).completeOneTimeNotification();
        verify(schedulerRepository(scheduler), never()).save(n);
    }

    @Test
    void lastUsesScheduleServiceButNeverDirectRealtimeDurationPath() {
        ArrivalNotification n = notification(NotificationScheduleType.LAST_TRANSIT);
        TransitScheduleService schedules = mock(TransitScheduleService.class);
        when(schedules.evaluate(eq(n), eq(LocalDate.of(2026, 8, 27)), any(), any())).thenReturn(
                new TransitScheduleService.Decision(LocalDateTime.of(2026, 8, 27, 23, 10),
                        LocalDateTime.of(2026, 8, 27, 23, 20), DeliveryPhase.BASE,
                        LocalDateTime.of(2026, 8, 27, 23, 20), LocalDateTime.of(2026, 8, 27, 23, 20), false, 30));
        NotificationDeliveryService delivery = mock(NotificationDeliveryService.class);
        TransitApiService transit = mock(TransitApiService.class);
        NotificationScheduler scheduler = new NotificationScheduler(mock(ArrivalNotificationRepository.class), transit,
                new RepeatDaysService(), delivery, schedules);
        ReflectionTestUtils.setField(scheduler, "timeZone", "Asia/Seoul");
        ReflectionTestUtils.setField(scheduler, "clock", Clock.fixed(at("2026-08-27T23:10"), ZoneOffset.UTC));
        when(schedulerRepository(scheduler).findAllByIsActiveTrue()).thenReturn(List.of(n));
        scheduler.scheduleArrivalNotifications();
        verify(transit, never()).getRealTimeDuration(anyString());
        verify(delivery).prepare(any(), anyInt(), any(), any(), anyInt(), any(), eq(DeliveryPhase.BASE));
    }

    private ArrivalNotification notification(NotificationScheduleType type) {
        ArrivalNotification n = mock(ArrivalNotification.class);
        when(n.getScheduleType()).thenReturn(type); when(n.getRepeatDays()).thenReturn(0);
        when(n.getLastSentDate()).thenReturn(null); when(n.getReminderOffsetMinutes()).thenReturn(10);
        when(n.getReminderOffsetMinutesList()).thenReturn(List.of(10)); when(n.getRouteDetails()).thenReturn("route");
        when(n.getIsActive()).thenReturn(true); when(n.getTargetArrivalTime()).thenReturn(null);
        return n;
    }
    private NotificationScheduler scheduler(ArrivalNotification n, TransitScheduleService schedules,
                                             NotificationDeliveryService delivery, String time) {
        ArrivalNotificationRepository repository = mock(ArrivalNotificationRepository.class);
        when(repository.findAllByIsActiveTrue()).thenReturn(List.of(n));
        NotificationScheduler result = new NotificationScheduler(repository, mock(TransitApiService.class),
                new RepeatDaysService(), delivery, schedules);
        ReflectionTestUtils.setField(result, "timeZone", "Asia/Seoul");
        ReflectionTestUtils.setField(result, "clock", Clock.fixed(at(time), ZoneOffset.UTC));
        return result;
    }
    private ArrivalNotificationRepository schedulerRepository(NotificationScheduler scheduler) {
        return (ArrivalNotificationRepository) ReflectionTestUtils.getField(scheduler, "arrivalNotificationRepository");
    }
    private LocalDateTime toUtc(LocalDateTime value) {
        return value.atZone(SEOUL).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }
    private Instant at(String value) { return ZonedDateTime.parse(value + "+09:00").toInstant(); }
}
