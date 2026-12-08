package com.OnETA.service;

import com.OnETA.entity.ArrivalNotification;
import com.OnETA.entity.NotificationDelivery;
import com.OnETA.entity.NotificationDeliveryStatus;
import com.OnETA.entity.User;
import com.OnETA.entity.UserDeviceToken;
import com.OnETA.entity.DeliveryPhase;
import com.OnETA.config.NotificationRetryProperties;
import com.OnETA.repository.ArrivalNotificationRepository;
import com.OnETA.repository.NotificationDeliveryRepository;
import com.OnETA.repository.UserDeviceTokenRepository;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Instant;
import java.time.Clock;
import java.time.ZoneOffset;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import org.mockito.ArgumentCaptor;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.assertThat;

class NotificationDeliveryServiceTest {

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = com.OnETA.entity.NotificationScheduleType.class,
            names = {"FIRST_TRANSIT", "LAST_TRANSIT"})
    void scheduledTransitBodyDoesNotIncludeNullArrivalTime(com.OnETA.entity.NotificationScheduleType type) {
        var deliveries = mock(NotificationDeliveryRepository.class);
        var tokens = mock(UserDeviceTokenRepository.class);
        User user = mock(User.class);
        when(user.getId()).thenReturn(1L);
        when(tokens.findByUserId(1L)).thenReturn(Optional.of(new UserDeviceToken(user, "token")));
        ArrivalNotification notification = new ArrivalNotification(user, "경로", List.of(10), 0,
                null, "{\"originAddress\":\"집\",\"destinationAddress\":\"학교\"}", type);
        NotificationDeliveryService service = new NotificationDeliveryService(deliveries,
                mock(ArrivalNotificationRepository.class), tokens, mock(FcmPushService.class), mock(AddressSearchService.class),
                mock(PlatformTransactionManager.class), retryProperties(),
                mock(ScheduledExecutorService.class), new Semaphore(4));
        LocalDateTime scheduled = LocalDateTime.of(2026, 9, 18, 9, 0);
        assertThat(service.prepare(notification, 30, scheduled.toLocalDate(), scheduled,
                10, scheduled.plusMinutes(10), DeliveryPhase.BASE)).isTrue();
        ArgumentCaptor<NotificationDelivery> saved = ArgumentCaptor.forClass(NotificationDelivery.class);
        verify(deliveries).save(saved.capture());
        String category = type == com.OnETA.entity.NotificationScheduleType.FIRST_TRANSIT ? "첫차" : "막차";
        assertThat(saved.getValue().getTitle()).isEqualTo(category + " · 출발까지 10분");
        assertThat(saved.getValue().getBody()).doesNotContain("null", "목표 도착", "예상 출발")
                .contains("집 → 학교", "출발 권장 시간 18:10", category);
    }

    @Test
    void missingFcmTokenDoesNotCompleteOrDeactivateTransitSetting() {
        NotificationDeliveryRepository deliveries = mock(NotificationDeliveryRepository.class);
        ArrivalNotificationRepository notifications = mock(ArrivalNotificationRepository.class);
        UserDeviceTokenRepository tokens = mock(UserDeviceTokenRepository.class);
        User user = mock(User.class);
        when(user.getId()).thenReturn(1L);
        when(tokens.findByUserId(1L)).thenReturn(Optional.empty());
        ArrivalNotification notification = mock(ArrivalNotification.class);
        when(notification.getId()).thenReturn(10L);
        when(notification.getUser()).thenReturn(user);
        when(notification.getName()).thenReturn("막차 알림");

        NotificationDeliveryService service = new NotificationDeliveryService(
                deliveries, notifications, tokens, mock(FcmPushService.class), mock(AddressSearchService.class),
                mock(PlatformTransactionManager.class), retryProperties(),
                mock(ScheduledExecutorService.class), new Semaphore(4));

        boolean created = service.prepare(notification, 30, LocalDate.of(2026, 10, 2),
                LocalDateTime.of(2026, 10, 3, 0, 16), 5,
                LocalDateTime.of(2026, 10, 3, 0, 21), DeliveryPhase.BASE);

        assertThat(created).isFalse();
        verify(deliveries, never()).save(any());
        verify(notification, never()).completeOneTimeNotification();
        verify(notification, never()).toggleActive(false);
    }

    @Test
    void sentDeliveryIsNotDispatchedAgain() {
        NotificationDeliveryRepository deliveries = mock(NotificationDeliveryRepository.class);
        ArrivalNotificationRepository notifications = mock(ArrivalNotificationRepository.class);
        UserDeviceTokenRepository tokens = mock(UserDeviceTokenRepository.class);
        FcmPushService fcm = mock(FcmPushService.class);
        PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
        when(transactionManager.getTransaction(any())).thenReturn(null);

        ArrivalNotification notification = mock(ArrivalNotification.class);
        when(notification.getRepeatDays()).thenReturn(21);
        when(notification.getIsActive()).thenReturn(true);
        User user = mock(User.class);
        when(user.getId()).thenReturn(1L);
        when(notification.getUser()).thenReturn(user);
        when(tokens.findByUserId(1L)).thenReturn(Optional.of(new UserDeviceToken(user, "token")));
        NotificationDelivery delivery = new NotificationDelivery(
                notification, LocalDate.of(2026, 8, 10), "token", "title", "body",
                java.time.LocalDateTime.of(2026, 8, 10, 9, 0),
                java.time.LocalDateTime.of(2026, 8, 10, 9, 10));
        ReflectionTestUtils.setField(delivery, "id", 1L);
        when(deliveries.findProcessable(any(), any(), any())).thenReturn(List.of(delivery));
        when(deliveries.findByIdForUpdate(1L)).thenReturn(Optional.of(delivery));
        when(deliveries.findById(1L)).thenReturn(Optional.of(delivery));
        ScheduledExecutorService retryExecutor = mock(ScheduledExecutorService.class);

        NotificationDeliveryService service = new NotificationDeliveryService(
                deliveries, notifications, tokens, fcm, mock(AddressSearchService.class), transactionManager,
                retryProperties(), retryExecutor, new Semaphore(4));
        ReflectionTestUtils.setField(service, "clock",
                Clock.fixed(Instant.parse("2026-08-10T09:00:00Z"), ZoneOffset.UTC));

        service.processPending();
        service.processPending();

        verify(fcm, times(1)).sendPushMessage("token", "title", "body",
                java.time.LocalDateTime.of(2026, 8, 10, 9, 10), java.util.Map.of("type", "normal"));
        verify(deliveries, times(2)).save(delivery);
    }

    @Test
    void dispatchUsesCurrentTokenInsteadOfStaleScheduledToken() {
        TestFixture fixture = fixture();
        when(fixture.tokens.findByUserId(1L))
                .thenReturn(Optional.of(new UserDeviceToken(fixture.user, "current-token")));

        fixture.service.processDelivery(1L);

        verify(fixture.fcm).sendPushMessage("current-token", "title", "body",
                LocalDateTime.of(2026, 8, 10, 9, 10), java.util.Map.of("type", "normal"));
        assertThat(fixture.delivery.getDeviceToken()).isEqualTo("current-token");
        assertThat(fixture.delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.SENT);
    }

    @Test
    void retriesResolveNewlyRotatedToken() {
        TestFixture fixture = fixture();
        doThrow(new FcmPushException("UNAVAILABLE", "temporary", false, null))
                .doNothing().when(fixture.fcm).sendPushMessage(any(), any(), any(), any(), any());

        fixture.service.processPending();
        assertThat(fixture.delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.PENDING);
        when(fixture.tokens.findByUserId(1L))
                .thenReturn(Optional.of(new UserDeviceToken(fixture.user, "rotated-token")));
        ReflectionTestUtils.setField(fixture.service, "clock",
                Clock.fixed(Instant.parse("2026-08-10T09:00:11Z"), ZoneOffset.UTC));
        fixture.service.processPending();

        verify(fixture.fcm).sendPushMessage("token", "title", "body",
                LocalDateTime.of(2026, 8, 10, 9, 10), java.util.Map.of("type", "normal"));
        verify(fixture.fcm).sendPushMessage("rotated-token", "title", "body",
                LocalDateTime.of(2026, 8, 10, 9, 10), java.util.Map.of("type", "normal"));
        assertThat(fixture.delivery.getDeviceToken()).isEqualTo("rotated-token");
        assertThat(fixture.delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.SENT);
    }

    @Test
    void missingCurrentTokenFailsWithoutSendingToStaleToken() {
        TestFixture fixture = fixture();
        when(fixture.tokens.findByUserId(1L)).thenReturn(Optional.empty());

        fixture.service.processDelivery(1L);

        assertThat(fixture.delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.FAILED);
        assertThat(fixture.delivery.getLastErrorCode()).isEqualTo("NO_DEVICE_TOKEN");
        verifyNoInteractions(fixture.fcm);
    }

    @Test
    void revisedScheduleCreatesNewOutboxRecordEvenWhenOldRevisionWasSent() {
        var deliveries = mock(NotificationDeliveryRepository.class);
        var tokens = mock(UserDeviceTokenRepository.class);
        User user = mock(User.class);
        when(user.getId()).thenReturn(1L);
        when(tokens.findByUserId(1L)).thenReturn(Optional.of(new UserDeviceToken(user, "token")));
        ArrivalNotification notification = new ArrivalNotification(user, "수정된 일정", List.of(3), 0,
                java.time.LocalTime.of(16, 0), "{}", com.OnETA.entity.NotificationScheduleType.NORMAL);
        ReflectionTestUtils.setField(notification, "id", 185L);
        notification.updateLastSentDate(LocalDate.of(2026, 10, 28));
        notification.advanceScheduleRevision();
        NotificationDeliveryService service = new NotificationDeliveryService(deliveries,
                mock(ArrivalNotificationRepository.class), tokens, mock(FcmPushService.class),
                mock(AddressSearchService.class), mock(PlatformTransactionManager.class), retryProperties(),
                mock(ScheduledExecutorService.class), new Semaphore(4));
        LocalDate date = LocalDate.of(2026, 10, 28);
        LocalDateTime scheduled = LocalDateTime.of(2026, 10, 28, 6, 57);

        service.prepare(notification, 20, date, scheduled);

        ArgumentCaptor<NotificationDelivery> captor = ArgumentCaptor.forClass(NotificationDelivery.class);
        verify(deliveries).save(captor.capture());
        assertThat(captor.getValue().getScheduleRevision()).isEqualTo(1L);
        verify(deliveries).findByNotificationIdAndDeliveryDateAndScheduleRevision(185L, date, 1L);
    }

    @Test
    void supersededPendingDeliveryIsExpiredBeforeFcmSend() {
        TestFixture fixture = fixture();
        when(fixture.notification.getScheduleRevision()).thenReturn(1L);

        fixture.service.processDelivery(1L);

        assertThat(fixture.delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.EXPIRED);
        assertThat(fixture.delivery.getLastErrorCode()).isEqualTo("SCHEDULE_REVISED");
        verifyNoInteractions(fixture.fcm);
    }

    @Test
    void revisionChangeDuringFcmSendDoesNotDeactivateNewSchedule() {
        TestFixture fixture = fixture();
        var revision = new java.util.concurrent.atomic.AtomicLong(0L);
        when(fixture.notification.getScheduleRevision()).thenAnswer(i -> revision.get());
        doAnswer(invocation -> {
            revision.set(1L);
            return null;
        }).when(fixture.fcm).sendPushMessage(any(), any(), any(), any(), any());

        fixture.service.processDelivery(1L);

        assertThat(fixture.delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.EXPIRED);
        assertThat(fixture.delivery.getLastErrorCode()).isEqualTo("SCHEDULE_REVISED");
        assertThat(fixture.delivery.getSentAt()).isEqualTo(LocalDateTime.of(2026, 8, 10, 9, 0));
        verify(fixture.notification, never()).updateLastSentDate(any());
        verify(fixture.notification, never()).completeOneTimeNotification();
    }

    @Test
    void acceptedPushRecordsTimestampWhenRevisionIsExpiredDuringFcmCall() {
        TestFixture fixture = fixture();
        doAnswer(invocation -> {
            fixture.delivery.markExpired("SCHEDULE_REVISED", "settings changed");
            return null;
        }).when(fixture.fcm).sendPushMessage(any(), any(), any(), any(), any());

        fixture.service.processDelivery(1L);

        assertThat(fixture.delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.EXPIRED);
        assertThat(fixture.delivery.getSentAt()).isEqualTo(LocalDateTime.of(2026, 8, 10, 9, 0));
        verify(fixture.notification, never()).updateLastSentDate(any());
    }

    @Test
    void transientFailureSchedulesFirstRetryAfterTwoSeconds() {
        TestFixture fixture = fixture();
        doThrow(new FcmPushException("UNAVAILABLE", "temporarily unavailable", false, null))
                .when(fixture.fcm).sendPushMessage(any(), any(), any(), any(), any());

        fixture.service.processPending();

        assertThat(fixture.delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.PENDING);
        assertThat(fixture.delivery.getAttempts()).isEqualTo(1);
        assertThat(fixture.delivery.getNextAttemptAt())
                .isEqualTo(java.time.LocalDateTime.of(2026, 8, 10, 9, 0, 10));
    }

    @Test
    void secondAndThirdFailuresUseFiveAndTenSecondDelays() {
        TestFixture secondAttempt = fixture();
        ReflectionTestUtils.setField(secondAttempt.delivery, "attempts", 1);
        doThrow(new FcmPushException("UNAVAILABLE", "temporarily unavailable", false, null))
                .when(secondAttempt.fcm).sendPushMessage(any(), any(), any(), any(), any());
        secondAttempt.service.processPending();
        assertThat(secondAttempt.delivery.getNextAttemptAt())
                .isEqualTo(java.time.LocalDateTime.of(2026, 8, 10, 9, 0, 20));

        TestFixture thirdAttempt = fixture();
        ReflectionTestUtils.setField(thirdAttempt.delivery, "attempts", 2);
        doThrow(new FcmPushException("UNAVAILABLE", "temporarily unavailable", false, null))
                .when(thirdAttempt.fcm).sendPushMessage(any(), any(), any(), any(), any());
        thirdAttempt.service.processPending();
        assertThat(thirdAttempt.delivery.getNextAttemptAt())
                .isEqualTo(java.time.LocalDateTime.of(2026, 8, 10, 9, 0, 40));
    }

    @Test
    void retryAfterTakesPriorityForQuotaFailure() {
        TestFixture fixture = fixture();
        doThrow(new FcmPushException("QUOTA_EXCEEDED", "quota", false,
                Duration.ofSeconds(60), null))
                .when(fixture.fcm).sendPushMessage(any(), any(), any(), any(), any());

        fixture.service.processPending();

        assertThat(fixture.delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.PENDING);
        assertThat(fixture.delivery.getNextAttemptAt())
                .isEqualTo(LocalDateTime.of(2026, 8, 10, 9, 1));
    }

    @Test
    void fourthAttemptFailureRemainsRetryableBeforeDeadline() {
        TestFixture fixture = fixture();
        ReflectionTestUtils.setField(fixture.delivery, "attempts", 3);
        doThrow(new FcmPushException("UNAVAILABLE", "temporarily unavailable", false, null))
                .when(fixture.fcm).sendPushMessage(any(), any(), any(), any(), any());

        fixture.service.processPending();

        assertThat(fixture.delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.PENDING);
        assertThat(fixture.delivery.getNextAttemptAt()).isNotNull();
    }

    @Test
    void deliveryBeforeNextAttemptAtCannotBeClaimed() {
        TestFixture fixture = fixture();
        fixture.delivery.markTransientFailure(
                java.time.LocalDateTime.of(2026, 8, 10, 9, 1), "UNAVAILABLE", "retry");

        assertThat(fixture.service.claim(1L)).isFalse();
        assertThat(fixture.delivery.getAttempts()).isZero();
    }

    @Test
    void attemptsBeyondPreviousLimitRemainRetryableBeforeDeadline() {
        TestFixture fixture = fixture();
        when(fixture.notification.getRepeatDays()).thenReturn(0);
        ReflectionTestUtils.setField(fixture.delivery, "attempts", 4);
        doThrow(new FcmPushException("UNAVAILABLE", "temporarily unavailable", false, null))
                .when(fixture.fcm).sendPushMessage(any(), any(), any(), any(), any());

        fixture.service.processPending();

        assertThat(fixture.delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.PENDING);
        assertThat(fixture.delivery.getAttempts()).isEqualTo(5);
        assertThat(fixture.delivery.getNextAttemptAt()).isNotNull();
    }

    @Test
    void unregisteredTokenFailsAndDeletesOnlyTheSameCurrentToken() {
        TestFixture fixture = fixture();
        doThrow(new FcmPushException("UNREGISTERED", "unregistered", true, null))
                .when(fixture.fcm).sendPushMessage(any(), any(), any(), any(), any());
        UserDeviceToken token = mock(UserDeviceToken.class);
        when(token.getDeviceToken()).thenReturn("token");
        when(fixture.tokens.findByUserIdAndDeviceToken(1L, "token")).thenReturn(Optional.of(token));

        fixture.service.processPending();

        assertThat(fixture.delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.FAILED);
        verify(fixture.tokens).delete(token);
    }

    @Test
    void configurationPermanentFailureDoesNotDeleteToken() {
        TestFixture fixture = fixture();
        doThrow(new FcmPushException("SENDER_ID_MISMATCH", "sender mismatch", true, null))
                .when(fixture.fcm).sendPushMessage(any(), any(), any(), any(), any());

        fixture.service.processPending();

        assertThat(fixture.delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.FAILED);
        verify(fixture.tokens, never()).delete(any());
    }

    @Test
    void updatedTokenIsNotDeletedAfterOldTokenFails() {
        TestFixture fixture = fixture();
        doThrow(new FcmPushException("UNREGISTERED", "unregistered", true, null))
                .when(fixture.fcm).sendPushMessage(any(), any(), any(), any(), any());
        when(fixture.tokens.findByUserIdAndDeviceToken(1L, "token")).thenReturn(Optional.empty());

        fixture.service.processPending();

        verify(fixture.tokens, never()).delete(any());
    }

    @Test
    void prepareDoesNotUpdateNotificationSentState() {
        TestFixture fixture = fixture();
        ArrivalNotification notification = fixture.notification;
        User user = fixture.user;
        when(notification.getId()).thenReturn(2L);
        when(notification.getUser()).thenReturn(user);
        when(notification.getName()).thenReturn("출근");
        when(notification.getTargetArrivalTime()).thenReturn(java.time.LocalTime.of(18, 30));
        when(notification.getReminderOffsetMinutes()).thenReturn(10);
        when(user.getId()).thenReturn(1L);
        UserDeviceToken token = mock(UserDeviceToken.class);
        when(token.getDeviceToken()).thenReturn("token");

        NotificationDeliveryRepository deliveries = mock(NotificationDeliveryRepository.class);
        when(deliveries.findByNotificationIdAndDeliveryDateAndScheduleRevision(2L, LocalDate.of(2026, 8, 10), 0L))
                .thenReturn(Optional.empty());
        UserDeviceTokenRepository tokens = mock(UserDeviceTokenRepository.class);
        when(tokens.findByUserId(1L)).thenReturn(Optional.of(token));
        NotificationDeliveryService service = new NotificationDeliveryService(
                deliveries, mock(ArrivalNotificationRepository.class), tokens,
                mock(FcmPushService.class), mock(AddressSearchService.class), mock(PlatformTransactionManager.class),
                retryProperties(), mock(ScheduledExecutorService.class), new Semaphore(4));

        LocalDateTime scheduledAt = LocalDateTime.of(2026, 8, 10, 8, 59, 58);
        service.prepare(notification, 30, LocalDate.of(2026, 8, 10), scheduledAt);

        verify(notification, never()).updateLastSentDate(any());
        verify(notification, never()).completeOneTimeNotification();
        ArgumentCaptor<NotificationDelivery> deliveryCaptor = ArgumentCaptor.forClass(NotificationDelivery.class);
        verify(deliveries).save(deliveryCaptor.capture());
        assertThat(deliveryCaptor.getValue().getTitle()).isEqualTo("내 일정 · 출발까지 10분");
        assertThat(deliveryCaptor.getValue().getBody()).isEqualTo(
                "출근\n출발 권장 시간 18:09 · 목표 도착 18:30\n예상 소요 시간: 30분");
        assertThat(deliveryCaptor.getValue().getScheduledAt()).isEqualTo(scheduledAt);
        assertThat(deliveryCaptor.getValue().getHardDeadlineAt())
                .isEqualTo(LocalDateTime.of(2026, 8, 10, 9, 9, 58));
    }

    @Test
    void deadlineReachedPreventsFcmCallAndExpiresDelivery() {
        TestFixture fixture = fixture();
        ReflectionTestUtils.setField(fixture.service, "clock",
                Clock.fixed(Instant.parse("2026-08-10T09:10:00Z"), ZoneOffset.UTC));

        fixture.service.processPending();

        assertThat(fixture.delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.EXPIRED);
        verify(fixture.fcm, never()).sendPushMessage(any(), any(), any(), any(), any());
    }

    @Test
    void successfulDeliveryStoresSentAtAndCanCalculateLatency() {
        TestFixture fixture = fixture();
        ReflectionTestUtils.setField(fixture.delivery, "scheduledAt",
                java.time.LocalDateTime.of(2026, 8, 10, 8, 59, 58));

        fixture.service.processDelivery(1L);

        assertThat(fixture.delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.SENT);
        assertThat(fixture.delivery.getSentAt())
                .isEqualTo(java.time.LocalDateTime.of(2026, 8, 10, 9, 0));
        assertThat(fixture.delivery.getDeliveryLatency()).isEqualTo(java.time.Duration.ofSeconds(2));
    }

    @Test
    void recoveryDeliveryUsesExistingRetryPipelineAndIsSentOnlyOnce() {
        TestFixture fixture = fixture();
        ReflectionTestUtils.setField(fixture.delivery, "deliveryPhase", DeliveryPhase.RECOVERY);
        doThrow(new FcmPushException("UNAVAILABLE", "temporary", false, null))
                .doNothing().when(fixture.fcm).sendPushMessage(any(), any(), any(), any(), any());

        fixture.service.processPending();
        assertThat(fixture.delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.PENDING);
        ReflectionTestUtils.setField(fixture.service, "clock",
                Clock.fixed(Instant.parse("2026-08-10T09:00:11Z"), ZoneOffset.UTC));
        ReflectionTestUtils.setField(fixture.delivery, "nextAttemptAt",
                LocalDateTime.of(2026, 8, 10, 9, 0, 10));
        fixture.service.processPending();

        assertThat(fixture.delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.SENT);
        verify(fixture.fcm, times(2)).sendPushMessage("token", "title", "body",
                LocalDateTime.of(2026, 8, 10, 9, 10), java.util.Map.of("type", "normal"));
    }

    @Test
    void nonFinalReminderDoesNotCompleteOneTimeNotification() {
        TestFixture fixture = fixture();
        when(fixture.notification.getRepeatDays()).thenReturn(0);
        when(fixture.notification.getReminderOffsetMinutes()).thenReturn(5);
        when(fixture.notification.getReminderOffsetMinutesList()).thenReturn(List.of(5, 10, 30));
        ReflectionTestUtils.setField(fixture.delivery, "reminderOffsetMinutes", 10);

        fixture.service.processDelivery(1L);

        verify(fixture.notification, never()).completeOneTimeNotification();
        verify(fixture.notification, never()).updateLastSentDate(any());
    }

    @Test
    void finalReminderCompletesOneTimeNotificationAfterSuccessfulSend() {
        TestFixture fixture = fixture();
        when(fixture.notification.getRepeatDays()).thenReturn(0);
        when(fixture.notification.getReminderOffsetMinutes()).thenReturn(5);
        when(fixture.notification.getReminderOffsetMinutesList()).thenReturn(List.of(5, 10, 30));
        ReflectionTestUtils.setField(fixture.delivery, "reminderOffsetMinutes", 5);

        fixture.service.processDelivery(1L);

        verify(fixture.notification).updateLastSentDate(LocalDate.of(2026, 8, 10));
        verify(fixture.notification).completeOneTimeNotification();
    }

    @Test
    void permanentFailureCompletesOnlyFinalReminder() {
        TestFixture nonFinal = fixture();
        when(nonFinal.notification.getRepeatDays()).thenReturn(0);
        when(nonFinal.notification.getReminderOffsetMinutes()).thenReturn(5);
        when(nonFinal.notification.getReminderOffsetMinutesList()).thenReturn(List.of(5, 10, 30));
        ReflectionTestUtils.setField(nonFinal.delivery, "reminderOffsetMinutes", 10);
        doThrow(new FcmPushException("SENDER_ID_MISMATCH", "permanent", true, null))
                .when(nonFinal.fcm).sendPushMessage(any(), any(), any(), any(), any());

        nonFinal.service.processPending();

        verify(nonFinal.notification, never()).completeOneTimeNotification();

        TestFixture finalReminder = fixture();
        when(finalReminder.notification.getRepeatDays()).thenReturn(0);
        when(finalReminder.notification.getReminderOffsetMinutes()).thenReturn(5);
        when(finalReminder.notification.getReminderOffsetMinutesList()).thenReturn(List.of(5, 10, 30));
        ReflectionTestUtils.setField(finalReminder.delivery, "reminderOffsetMinutes", 5);
        doThrow(new FcmPushException("SENDER_ID_MISMATCH", "permanent", true, null))
                .when(finalReminder.fcm).sendPushMessage(any(), any(), any(), any(), any());

        finalReminder.service.processPending();

        verify(finalReminder.notification).completeOneTimeNotification();
    }


    @Test
    void failedTransitFinalReminderRemainsActive() {
        TestFixture fixture = fixture();
        when(fixture.notification.getScheduleType()).thenReturn(com.OnETA.entity.NotificationScheduleType.LAST_TRANSIT);
        when(fixture.notification.getRepeatDays()).thenReturn(0);
        when(fixture.notification.getReminderOffsetMinutes()).thenReturn(5);
        when(fixture.notification.getReminderOffsetMinutesList()).thenReturn(List.of(5));
        ReflectionTestUtils.setField(fixture.delivery, "reminderOffsetMinutes", 5);
        doThrow(new FcmPushException("SENDER_ID_MISMATCH", "permanent", true, null))
                .when(fixture.fcm).sendPushMessage(any(), any(), any(), any(), any());
        fixture.service.processPending();
        assertThat(fixture.delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.FAILED);
        verify(fixture.notification, never()).completeOneTimeNotification();
        verify(fixture.notification, never()).updateLastSentDate(any());
    }

    @Test
    void expiredTransitFinalReminderRemainsActive() {
        TestFixture fixture = fixture();
        when(fixture.notification.getScheduleType()).thenReturn(com.OnETA.entity.NotificationScheduleType.FIRST_TRANSIT);
        when(fixture.notification.getRepeatDays()).thenReturn(0);
        when(fixture.notification.getReminderOffsetMinutesList()).thenReturn(List.of(0));
        ReflectionTestUtils.setField(fixture.service, "clock",
                Clock.fixed(Instant.parse("2026-08-10T09:10:00Z"), ZoneOffset.UTC));
        fixture.service.processPending();
        assertThat(fixture.delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.EXPIRED);
        verify(fixture.notification, never()).completeOneTimeNotification();
    }

    @Test
    void changedTransitSnapshotExpiresStaleRetryBeforeFcm() {
        TestFixture fixture = fixture();
        var type = com.OnETA.entity.NotificationScheduleType.LAST_TRANSIT;
        when(fixture.notification.getScheduleType()).thenReturn(type);
        when(fixture.notification.getReminderOffsetMinutesList()).thenReturn(List.of(10));
        ReflectionTestUtils.setField(fixture.delivery, "reminderOffsetMinutes", 10);
        var schedules = mock(TransitScheduleService.class);
        var departure = LocalDateTime.of(2026, 8, 10, 18, 0);
        var snapshot = new com.OnETA.entity.ScheduleSnapshot(fixture.notification, fixture.delivery.getDeliveryDate(),
                type, "route", departure, departure.minusMinutes(10), departure.minusMinutes(20), departure, 30);
        when(schedules.currentDeliverySnapshot(fixture.notification, fixture.delivery.getDeliveryDate()))
                .thenReturn(Optional.of(snapshot));
        fixture.service.setTransitScheduleService(schedules);
        fixture.service.processPending();
        assertThat(fixture.delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.EXPIRED);
        verify(fixture.fcm, never()).sendPushMessage(any(), any(), any(), any(), any());
    }

    @Test
    void missingTransitSnapshotDoesNotSendLegacyPayload() {
        TestFixture fixture = fixture();
        when(fixture.notification.getScheduleType()).thenReturn(com.OnETA.entity.NotificationScheduleType.LAST_TRANSIT);
        var schedules = mock(TransitScheduleService.class);
        when(schedules.currentDeliverySnapshot(any(), any())).thenReturn(Optional.empty());
        fixture.service.setTransitScheduleService(schedules);
        fixture.service.processPending();
        assertThat(fixture.delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.PENDING);
        assertThat(fixture.delivery.getLastErrorCode()).isEqualTo("TRANSIT_SNAPSHOT_MISSING");
        verifyNoInteractions(fixture.fcm);
    }

    @Test
    void laterSnapshotRescuesExpiredOldDeadlineAndUpdatesPayload() {
        TestFixture fixture = fixture();
        var type = com.OnETA.entity.NotificationScheduleType.LAST_TRANSIT;
        when(fixture.notification.getScheduleType()).thenReturn(type);
        when(fixture.notification.getReminderOffsetMinutesList()).thenReturn(List.of(10));
        ReflectionTestUtils.setField(fixture.delivery, "reminderOffsetMinutes", 10);
        ReflectionTestUtils.setField(fixture.delivery, "hardDeadlineAt", LocalDateTime.of(2026, 8, 10, 8, 59));
        var schedules = mock(TransitScheduleService.class);
        var departure = LocalDateTime.of(2026, 8, 10, 18, 8);
        var snapshot = new com.OnETA.entity.ScheduleSnapshot(fixture.notification, fixture.delivery.getDeliveryDate(),
                type, "route", departure, departure.minusMinutes(10), departure.minusMinutes(20), departure, 30);
        when(schedules.currentDeliverySnapshot(fixture.notification, fixture.delivery.getDeliveryDate()))
                .thenReturn(Optional.of(snapshot));
        fixture.service.setTransitScheduleService(schedules);
        var repository = (NotificationDeliveryRepository) ReflectionTestUtils.getField(fixture.service, "deliveryRepository");
        when(repository.findExpiredCandidates(any(), any())).thenReturn(List.of(fixture.delivery));
        fixture.service.processPending();
        assertThat(fixture.delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.SENT);
        assertThat(fixture.delivery.getHardDeadlineAt()).isEqualTo(LocalDateTime.of(2026, 8, 10, 9, 8));
        assertThat(fixture.delivery.getBody()).contains("18:08");
        verify(fixture.fcm).sendPushMessage(eq("token"), eq("막차 · 출발까지 8분"),
                contains("18:08"), eq(LocalDateTime.of(2026, 8, 10, 9, 8)),
                eq(java.util.Map.of("type", "firstandlast")));
    }

    @Test
    void normalDeliveryDoesNotReadTransitSnapshot() {
        TestFixture fixture = fixture();
        when(fixture.notification.getScheduleType()).thenReturn(com.OnETA.entity.NotificationScheduleType.NORMAL);
        var schedules = mock(TransitScheduleService.class);
        fixture.service.setTransitScheduleService(schedules);
        fixture.service.processPending();
        assertThat(fixture.delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.SENT);
        verifyNoInteractions(schedules);
    }

    @Test
    void conditionalNightBusWithoutLiveVehicleExpiresInsteadOfSendingPush() {
        TestFixture fixture = fixture();
        TransitScheduleService transit = mock(TransitScheduleService.class);
        fixture.service.setTransitScheduleService(transit);
        when(fixture.notification.isConditionalNightBus()).thenReturn(true);
        when(fixture.notification.getRouteDetails()).thenReturn("conditional-route");
        when(transit.confirmConditionalNightBusLive("conditional-route",
                LocalDateTime.of(2026, 8, 10, 9, 10))).thenReturn(false);

        fixture.service.processPending();

        assertThat(fixture.delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.EXPIRED);
        assertThat(fixture.delivery.getLastErrorCode()).isEqualTo("NIGHT_BUS_LIVE_UNVERIFIED");
        verifyNoInteractions(fixture.fcm);
    }

    @Test
    void conditionalNightBusWithMatchingLiveVehicleSendsNormally() {
        TestFixture fixture = fixture();
        TransitScheduleService transit = mock(TransitScheduleService.class);
        fixture.service.setTransitScheduleService(transit);
        when(fixture.notification.isConditionalNightBus()).thenReturn(true);
        when(fixture.notification.getRouteDetails()).thenReturn("conditional-route");
        when(transit.confirmConditionalNightBusLive("conditional-route",
                LocalDateTime.of(2026, 8, 10, 9, 10))).thenReturn(true);

        fixture.service.processPending();

        assertThat(fixture.delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.SENT);
        verify(fixture.fcm).sendPushMessage(any(), any(), any(), any(), any());
    }

    @Test
    void inactiveNotificationExpiresPendingDeliveryWithoutFcmCall() {
        TestFixture fixture = fixture();
        when(fixture.notification.getIsActive()).thenReturn(false);

        fixture.service.processPending();

        assertThat(fixture.delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.EXPIRED);
        assertThat(fixture.delivery.getLastErrorCode()).isEqualTo("NOTIFICATION_INACTIVE");
        verifyNoInteractions(fixture.fcm);
    }

    @Test
    void replacedTransitOutboxIsExpiredBeforeCallingFcm() {
        TestFixture fixture = fixture();
        when(fixture.notification.isTransitArchived()).thenReturn(true);
        fixture.service.processPending();
        assertThat(fixture.delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.EXPIRED);
        assertThat(fixture.delivery.getLastErrorCode()).isEqualTo("TRANSIT_REPLACED");
        verifyNoInteractions(fixture.fcm);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(com.OnETA.entity.NotificationScheduleType.class)
    void sendsNotificationTypeAsCustomData(com.OnETA.entity.NotificationScheduleType scheduleType) {
        TestFixture fixture = fixture();
        when(fixture.notification.getScheduleType()).thenReturn(scheduleType);

        fixture.service.processPending();

        String expectedType = scheduleType == com.OnETA.entity.NotificationScheduleType.NORMAL
                ? "normal" : "firstandlast";
        verify(fixture.fcm).sendPushMessage("token", "title", "body",
                LocalDateTime.of(2026, 8, 10, 9, 10), java.util.Map.of("type", expectedType));
        assertThat(fixture.delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.SENT);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(com.OnETA.entity.NotificationScheduleType.class)
    void resolvesLazyNotificationWithinTransactionButSendsOutsideTransaction(
            com.OnETA.entity.NotificationScheduleType scheduleType) {
        TestFixture fixture = fixture();
        var transactionManager = mock(PlatformTransactionManager.class);
        var transactionActive = new java.util.concurrent.atomic.AtomicBoolean();
        when(transactionManager.getTransaction(any())).thenAnswer(invocation -> {
            transactionActive.set(true);
            return mock(org.springframework.transaction.TransactionStatus.class);
        });
        doAnswer(invocation -> {
            transactionActive.set(false);
            return null;
        }).when(transactionManager).commit(any());
        doAnswer(invocation -> {
            transactionActive.set(false);
            return null;
        }).when(transactionManager).rollback(any());
        ReflectionTestUtils.setField(fixture.service, "transactionManager", transactionManager);

        var initializer = mock(org.hibernate.proxy.LazyInitializer.class);
        when(initializer.getImplementation()).thenAnswer(invocation -> {
            if (!transactionActive.get()) {
                throw new org.hibernate.LazyInitializationException("Could not initialize proxy - no session");
            }
            return fixture.notification;
        });
        var proxy = mock(com.OnETA.entity.Notification.class,
                withSettings().extraInterfaces(org.hibernate.proxy.HibernateProxy.class));
        when(((org.hibernate.proxy.HibernateProxy) proxy).asHibernateProxy())
                .thenReturn((org.hibernate.proxy.HibernateProxy) proxy);
        when(((org.hibernate.proxy.HibernateProxy) proxy).getHibernateLazyInitializer())
                .thenReturn(initializer);
        ReflectionTestUtils.setField(fixture.delivery, "notification", proxy);
        when(proxy.getRepeatDays()).thenReturn(21);
        when(proxy.getReminderOffsetMinutesList()).thenReturn(List.of(10));
        when(proxy.getReminderOffsetMinutes()).thenReturn(10);
        when(fixture.notification.getScheduleType()).thenReturn(scheduleType);
        doAnswer(invocation -> {
            assertThat(transactionActive.get()).isFalse();
            return null;
        }).when(fixture.fcm).sendPushMessage(any(), any(), any(), any(), any());

        fixture.service.processPending();

        String expectedType = scheduleType == com.OnETA.entity.NotificationScheduleType.NORMAL
                ? "normal" : "firstandlast";
        verify(fixture.fcm).sendPushMessage("token", "title", "body",
                LocalDateTime.of(2026, 8, 10, 9, 10), java.util.Map.of("type", expectedType));
        assertThat(fixture.delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.SENT);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.NullAndEmptySource
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "{\"originAddress\":\"126.9, 37.5\",\"destinationAddress\":\"학교\"}",
            "{\"originAddress\":\"집\",\"destinationAddress\":\"학교\"}"
    })
    void normalPushAlwaysUsesRouteName(String routeDetails) {
        TestFixture fixture = fixture();
        when(fixture.notification.getName()).thenReturn("학교 가는 길");
        when(fixture.notification.getRouteDetails()).thenReturn(routeDetails);
        assertThat(ReflectionTestUtils.invokeMethod(fixture.service, "notificationRoute", fixture.notification)
                .toString()).isEqualTo("학교 가는 길");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = com.OnETA.entity.NotificationScheduleType.class,
            names = {"FIRST_TRANSIT", "LAST_TRANSIT"})
    void transitPushResolvesCoordinateLabelsWithoutSavedAddresses(com.OnETA.entity.NotificationScheduleType type) {
        TestFixture fixture = fixture();
        when(fixture.notification.getScheduleType()).thenReturn(type);
        when(fixture.notification.getRouteDetails()).thenReturn("""
                {"route":{"originAddress":"(37.5, 126.9)","destinationAddress":"126.92, 37.55"}}
                """);
        AddressSearchService addresses = mock(AddressSearchService.class);
        when(addresses.reverseGeocode(126.9, 37.5)).thenReturn("서울 구로구 공원로 6");
        when(addresses.reverseGeocode(126.92, 37.55)).thenReturn("서울 마포구 와우산로 94");
        ReflectionTestUtils.setField(fixture.service, "addressSearchService", addresses);
        assertThat(ReflectionTestUtils.invokeMethod(fixture.service, "notificationRoute", fixture.notification)
                .toString()).isEqualTo("서울 구로구 공원로 6 → 서울 마포구 와우산로 94");
    }

    @Test
    void transitPushUsesEndpointPairAndKeepsKnownAddressWhenLookupFails() {
        TestFixture fixture = fixture();
        when(fixture.notification.getScheduleType()).thenReturn(com.OnETA.entity.NotificationScheduleType.LAST_TRANSIT);
        when(fixture.notification.getRouteDetails()).thenReturn("""
                {"originX":126.9,"originY":37.5,"route":{"originX":127.0,"destinationAddress":"학교"}}
                """);
        AddressSearchService addresses = mock(AddressSearchService.class);
        ReflectionTestUtils.setField(fixture.service, "addressSearchService", addresses);
        assertThat(ReflectionTestUtils.invokeMethod(fixture.service, "notificationRoute", fixture.notification)
                .toString()).isEqualTo("출발지 → 학교");
        verify(addresses).reverseGeocode(126.9, 37.5);
        verifyNoMoreInteractions(addresses);
    }

    private TestFixture fixture() {
        NotificationDeliveryRepository deliveries = mock(NotificationDeliveryRepository.class);
        ArrivalNotificationRepository notifications = mock(ArrivalNotificationRepository.class);
        UserDeviceTokenRepository tokens = mock(UserDeviceTokenRepository.class);
        FcmPushService fcm = mock(FcmPushService.class);
        PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
        when(transactionManager.getTransaction(any())).thenReturn(null);
        ArrivalNotification notification = mock(ArrivalNotification.class);
        User user = mock(User.class);
        when(notification.getRepeatDays()).thenReturn(21);
        when(notification.getIsActive()).thenReturn(true);
        when(notification.getUser()).thenReturn(user);
        when(user.getId()).thenReturn(1L);
        when(tokens.findByUserId(1L)).thenReturn(Optional.of(new UserDeviceToken(user, "token")));
        NotificationDelivery delivery = new NotificationDelivery(
                notification, LocalDate.of(2026, 8, 10), "token", "title", "body",
                java.time.LocalDateTime.of(2026, 8, 10, 9, 0),
                java.time.LocalDateTime.of(2026, 8, 10, 9, 10));
        ReflectionTestUtils.setField(delivery, "id", 1L);
        when(deliveries.findProcessable(any(), any(), any())).thenReturn(List.of(delivery));
        when(deliveries.findByIdForUpdate(1L)).thenReturn(Optional.of(delivery));
        when(deliveries.findById(1L)).thenReturn(Optional.of(delivery));
        NotificationDeliveryService service = new NotificationDeliveryService(
                deliveries, notifications, tokens, fcm, mock(AddressSearchService.class), transactionManager,
                retryProperties(), mock(ScheduledExecutorService.class), new Semaphore(4));
        ReflectionTestUtils.setField(service, "clock",
                Clock.fixed(Instant.parse("2026-08-10T09:00:00Z"), ZoneOffset.UTC));
        return new TestFixture(service, delivery, notification, user, tokens, fcm);
    }

    private NotificationRetryProperties retryProperties() {
        NotificationRetryProperties properties = new NotificationRetryProperties();
        properties.setJitterRatio(0.0);
        return properties;
    }

    private record TestFixture(NotificationDeliveryService service, NotificationDelivery delivery,
                               ArrivalNotification notification, User user,
                               UserDeviceTokenRepository tokens, FcmPushService fcm) {
    }
}
