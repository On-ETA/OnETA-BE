package com.OnETA.service;

import com.OnETA.entity.ArrivalNotification;
import com.OnETA.entity.NotificationDelivery;
import com.OnETA.entity.NotificationDeliveryStatus;
import com.OnETA.entity.DeliveryPhase;
import com.OnETA.config.NotificationRetryProperties;
import com.OnETA.repository.ArrivalNotificationRepository;
import com.OnETA.repository.NotificationDeliveryRepository;
import com.OnETA.repository.UserDeviceTokenRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;
import tools.jackson.databind.json.JsonMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.data.domain.PageRequest;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Duration;
import java.time.Clock;
import java.time.ZoneOffset;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ThreadLocalRandom;

@Service
@RequiredArgsConstructor
@Slf4j
public class NotificationDeliveryService {

    private static final Duration SENDING_RETRY_DELAY = Duration.ofMinutes(5);
    private static final int BATCH_SIZE = 100;

    private final NotificationDeliveryRepository deliveryRepository;
    private final ArrivalNotificationRepository arrivalNotificationRepository;
    private final UserDeviceTokenRepository userDeviceTokenRepository;
    private final FcmPushService fcmPushService;
    private final AddressSearchService addressSearchService;
    private final PlatformTransactionManager transactionManager;
    private final NotificationRetryProperties retryProperties;
    private final ScheduledExecutorService notificationRetryExecutor;
    private final Semaphore fcmSemaphore;

    @Value("${app.time-zone:Asia/Seoul}")
    private String timeZone = "Asia/Seoul";

    private static final JsonMapper ROUTE_MAPPER = JsonMapper.builder().build();
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm");

    private Clock clock = Clock.systemUTC();

    // Setter injection preserves existing direct-construction test fixtures.
    private TransitScheduleService transitScheduleService;

    @org.springframework.beans.factory.annotation.Autowired
    void setTransitScheduleService(TransitScheduleService transitScheduleService) {
        this.transitScheduleService = transitScheduleService;
    }
    private final ConcurrentMap<Long, ScheduledFuture<?>> retryTasks = new ConcurrentHashMap<>();

    /** The outbox record is committed before FCM is called. */
    @Transactional
    public void prepare(ArrivalNotification notification, int estimatedDuration,
                        LocalDate deliveryDate, LocalDateTime scheduledAt) {
        int reminderOffsetMinutes = notification.getReminderOffsetMinutes();
        if (deliveryRepository.findByNotificationIdAndDeliveryDateAndScheduleRevision(
                notification.getId(), deliveryDate, notification.getScheduleRevision()).isPresent()) return;
        prepareWithoutDuplicateCheck(notification, estimatedDuration, deliveryDate,
                scheduledAt, reminderOffsetMinutes);
    }

    @Transactional
    public boolean prepare(ArrivalNotification notification, int estimatedDuration,
                        LocalDate deliveryDate, LocalDateTime scheduledAt,
                        int reminderOffsetMinutes, LocalDateTime hardDeadlineAt,
                        DeliveryPhase phase) {
        if (scheduledAt == null || hardDeadlineAt == null) throw new IllegalArgumentException("scheduledAt/deadline 필수");
        // 스케줄러가 읽은 설정이 수정되었다면 이전 버전의 작업을 새로 만들지 않는다.
        if (isTransit(notification) && transitScheduleService != null
                && !transitScheduleService.lockCurrentRevision(notification)) return false;
        if (deliveryRepository.findByNotificationIdAndDeliveryDateAndReminderOffsetMinutesAndDeliveryPhaseAndScheduleRevision(
                notification.getId(), deliveryDate, reminderOffsetMinutes, phase,
                notification.getScheduleRevision()).isPresent()) return false;
        boolean[] created = {false};
        userDeviceTokenRepository.findByUserId(notification.getUser().getId()).ifPresent(token -> {
            LocalDateTime departureAt = phase == DeliveryPhase.RECOVERY
                    ? hardDeadlineAt : scheduledAt.plusMinutes(reminderOffsetMinutes);
            LocalDateTime titleReference = phase == DeliveryPhase.RECOVERY && nowUtc().isAfter(scheduledAt)
                    ? nowUtc() : scheduledAt;
            int minutesUntilDeparture = (int) Math.max(0,
                    (Duration.between(titleReference, departureAt).getSeconds() + 59) / 60);
            String title = notificationTitle(notification, minutesUntilDeparture);
            String body = notificationBody(notification, estimatedDuration, departureAt);
            deliveryRepository.save(new NotificationDelivery(notification, deliveryDate, reminderOffsetMinutes,
                    phase, token.getDeviceToken(), title, body, scheduledAt, hardDeadlineAt));
            created[0] = true;
        });
        return created[0];
    }

    @Transactional
    public void prepare(ArrivalNotification notification, int estimatedDuration,
                        LocalDate deliveryDate, LocalDateTime scheduledAt, int reminderOffsetMinutes) {
        if (scheduledAt == null) {
            throw new IllegalArgumentException("scheduledAt은 필수입니다.");
        }
        if (deliveryRepository.findByNotificationIdAndDeliveryDateAndReminderOffsetMinutesAndScheduleRevision(
                notification.getId(), deliveryDate, reminderOffsetMinutes,
                notification.getScheduleRevision()).isPresent()) return;

        prepareWithoutDuplicateCheck(notification, estimatedDuration, deliveryDate,
                scheduledAt, reminderOffsetMinutes);
    }

    private void prepareWithoutDuplicateCheck(ArrivalNotification notification, int estimatedDuration,
                                               LocalDate deliveryDate, LocalDateTime scheduledAt,
                                               int reminderOffsetMinutes) {
        userDeviceTokenRepository.findByUserId(notification.getUser().getId()).ifPresent(token -> {
            LocalDateTime departureAt = scheduledAt.plusMinutes(reminderOffsetMinutes);
            String title = notificationTitle(notification, reminderOffsetMinutes);
            String body = notificationBody(notification, estimatedDuration, departureAt);
            LocalDateTime hardDeadlineAt = scheduledAt.plusMinutes(
                    reminderOffsetMinutes);
        deliveryRepository.save(new NotificationDelivery(
                notification, deliveryDate, reminderOffsetMinutes, token.getDeviceToken(), title, body,
                    scheduledAt, hardDeadlineAt));
        });
    }

    private String notificationTitle(ArrivalNotification notification, int reminderOffsetMinutes) {
        String category = switch (notification.getScheduleType() == null
                ? com.OnETA.entity.NotificationScheduleType.NORMAL : notification.getScheduleType()) {
            case FIRST_TRANSIT -> "첫차";
            case LAST_TRANSIT -> "막차";
            default -> "내 일정";
        };
        return category + " · " + (reminderOffsetMinutes > 0
                ? "출발까지 " + reminderOffsetMinutes + "분" : "출발 시간입니다");
    }

    private String notificationBody(ArrivalNotification notification, int estimatedDuration,
                                    LocalDateTime departureAt) {
        String departureTime = departureAt.atOffset(ZoneOffset.UTC)
                .atZoneSameInstant(ZoneId.of(timeZone)).format(TIME_FORMAT);
        String prefix = notificationRoute(notification) + "\n출발 권장 시간 " + departureTime;
        if (notification.getScheduleType() == com.OnETA.entity.NotificationScheduleType.FIRST_TRANSIT) {
            return prefix + "\n첫차 이용을 위해 여유 있게 정류장 또는 역으로 이동해주세요.";
        }
        if (notification.getScheduleType() == com.OnETA.entity.NotificationScheduleType.LAST_TRANSIT) {
            return prefix + "\n막차 이용을 위해 환승 여유를 두고 정류장 또는 역으로 이동해주세요.";
        }
        String targetTime = notification.getTargetArrivalTime() == null ? ""
                : " · 목표 도착 " + notification.getTargetArrivalTime().format(TIME_FORMAT);
        return prefix + targetTime + "\n예상 소요 시간: " + estimatedDuration + "분";
    }

    private String notificationRoute(ArrivalNotification notification) {
        boolean transit = notification.getScheduleType() == com.OnETA.entity.NotificationScheduleType.FIRST_TRANSIT
                || notification.getScheduleType() == com.OnETA.entity.NotificationScheduleType.LAST_TRANSIT;
        if (!transit) {
            String name = notification.getName();
            return name == null || name.isBlank() ? "등록한 경로" : name.trim();
        }
        String details = notification.getRouteDetails();
        if (details != null && !details.isBlank()) {
            try {
                var root = ROUTE_MAPPER.readTree(details);
                var route = root.path("route").isObject() ? root.path("route") : root;
                String origin = endpointLabel(route, root, true);
                String destination = endpointLabel(route, root, false);
                return origin + " → " + destination;
            } catch (RuntimeException e) {
                log.debug("Cannot read notification route for push. notificationId={}", notification.getId());
            }
        }
        return "출발지 → 도착지";
    }

    private String endpointLabel(tools.jackson.databind.JsonNode route,
                                 tools.jackson.databind.JsonNode root, boolean origin) {
        String key = origin ? "originAddress" : "destinationAddress";
        String label = route.path(key).asText("").trim();
        if (label.isBlank()) label = root.path(key).asText("").trim();
        // Older clients used a numeric coordinate pair as the address label.
        var numbers = java.util.regex.Pattern.compile("[-+]?\\d+(?:\\.\\d+)?")
                .matcher(label);
        java.util.List<Double> coordinates = new java.util.ArrayList<>();
        while (numbers.find()) coordinates.add(Double.valueOf(numbers.group()));
        boolean coordinateLabel = coordinates.size() == 2
                && label.replaceAll("[-+]?\\d+(?:\\.\\d+)?", "")
                        .matches("[\\s,;()/\\[\\]:]*");
        if (!label.isBlank() && !coordinateLabel) return label;

        String xKey = origin ? "originX" : "destX";
        String yKey = origin ? "originY" : "destY";
        Double x = null, y = null;
        // Select a complete pair from one source, never mix axes.
        for (var source : java.util.List.of(route, root)) {
            if (source.path(xKey).isNumber() && source.path(yKey).isNumber()) {
                x = source.path(xKey).asDouble();
                y = source.path(yKey).asDouble();
                break;
            }
            var endpoint = source.path(origin ? "origin" : "destination");
            if (endpoint.path("x").isNumber() && endpoint.path("y").isNumber()) {
                x = endpoint.path("x").asDouble();
                y = endpoint.path("y").asDouble();
                break;
            }
        }
        if (x == null && coordinateLabel) {
            double first = coordinates.get(0), second = coordinates.get(1);
            x = first >= 124 && first <= 132 ? first : second;
            y = first >= 124 && first <= 132 ? second : first;
        }
        String address = addressSearchService.reverseGeocode(x, y);
        return address == null || address.isBlank() ? (origin ? "출발지" : "도착지") : address;
    }

    public void processPending() {
        LocalDateTime now = nowUtc();
        expireOverdueDeliveries(now);
        List<NotificationDelivery> deliveries = deliveryRepository.findProcessable(
                now, now.minus(SENDING_RETRY_DELAY), PageRequest.of(0, BATCH_SIZE));
        for (NotificationDelivery delivery : deliveries) {
            processDelivery(delivery.getId());
        }
    }

    void processDelivery(Long deliveryId) {
        if (!fcmSemaphore.tryAcquire()) {
            LocalDateTime retryAt = new TransactionTemplate(transactionManager)
                    .execute(status -> deferForConcurrency(deliveryId));
            if (retryAt != null) scheduleRetry(deliveryId, retryAt);
            return;
        }
        try {
            Boolean claimed = new TransactionTemplate(transactionManager)
                    .execute(status -> claim(deliveryId));
            if (!Boolean.TRUE.equals(claimed)) return;

            PushPayload payload = new TransactionTemplate(transactionManager)
                    .execute(status -> loadPushPayload(deliveryId));
            if (payload == null) return;
            if (payload.conditionalNightBus()
                    && (transitScheduleService == null
                    || !transitScheduleService.confirmConditionalNightBusLive(
                            payload.routeDetails(), payload.hardDeadlineAt()))) {
                new TransactionTemplate(transactionManager)
                        .executeWithoutResult(status -> expireUnverifiedNightBus(deliveryId));
                return;
            }
            fcmPushService.sendPushMessage(
                    payload.deviceToken(), payload.title(), payload.body(),
                    payload.hardDeadlineAt(), Map.of("type", payload.type()));
            new TransactionTemplate(transactionManager)
                    .executeWithoutResult(status -> markSent(deliveryId));
        } catch (Exception e) {
            LocalDateTime retryAt = new TransactionTemplate(transactionManager)
                    .execute(status -> markFailure(deliveryId, e));
            if (retryAt != null) scheduleRetry(deliveryId, retryAt);
            log.error("Notification delivery failed. deliveryId={}, reason={}",
                    deliveryId, e.getMessage());
        } finally {
            fcmSemaphore.release();
        }
    }

    // Resolve lazy entities while the session is open; only immutable values leave the transaction.
    private PushPayload loadPushPayload(Long deliveryId) {
        // 설정 변경의 bulk expiry와 발송 데이터 갱신을 동일한 행 잠금으로 직렬화한다.
        NotificationDelivery delivery = deliveryRepository.findByIdForUpdate(deliveryId).orElse(null);
        if (delivery == null || delivery.getStatus() != NotificationDeliveryStatus.SENDING) return null;
        ArrivalNotification notification = (ArrivalNotification)
                org.hibernate.Hibernate.unproxy(delivery.getNotification());
        if (delivery.getScheduleRevision() != notification.getScheduleRevision()) {
            delivery.markExpired("SCHEDULE_REVISED", "알림 설정이 수정되어 이전 예약을 발송하지 않습니다.");
            deliveryRepository.save(delivery);
            return null;
        }
        if (isTransit(notification) && Boolean.FALSE.equals(notification.getIsActive())) {
            delivery.markExpired("NOTIFICATION_INACTIVE", "비활성화된 알림은 발송하지 않습니다.");
            deliveryRepository.save(delivery);
            return null;
        }
        if (isTransit(notification) && !refreshTransitTiming(delivery, notification, true)) return null;
        String type = notification.getScheduleType() == com.OnETA.entity.NotificationScheduleType.FIRST_TRANSIT
                || notification.getScheduleType() == com.OnETA.entity.NotificationScheduleType.LAST_TRANSIT
                ? "firstandlast" : "normal";
        // Match depot pushes: resolve the user's current registered token at dispatch time.
        // Scheduled outbox records may contain a token that has since been rotated.
        String currentDeviceToken = userDeviceTokenRepository.findByUserId(notification.getUser().getId())
                .map(token -> token.getDeviceToken())
                .filter(token -> !token.isBlank())
                .orElseThrow(() -> new FcmPushException(
                        "NO_DEVICE_TOKEN", "현재 등록된 기기 토큰이 없습니다.", true, null));
        if (!currentDeviceToken.equals(delivery.getDeviceToken())) {
            // Also record which token was used so permanent-token error cleanup is correct.
            delivery.updateDeviceToken(currentDeviceToken);
            deliveryRepository.save(delivery);
        }
        return new PushPayload(currentDeviceToken, delivery.getTitle(), delivery.getBody(),
                delivery.getHardDeadlineAt(), type, notification.isConditionalNightBus(),
                notification.isConditionalNightBus() ? notification.getRouteDetails() : null);
    }

    private boolean isTransit(ArrivalNotification notification) {
        return notification.getScheduleType() == com.OnETA.entity.NotificationScheduleType.FIRST_TRANSIT
                || notification.getScheduleType() == com.OnETA.entity.NotificationScheduleType.LAST_TRANSIT;
    }

    /** 발송 직전 최신 스냅샷으로 대기 작업의 시간, 유효 기간 및 본문을 검증한다. */
    private boolean refreshTransitTiming(NotificationDelivery delivery, ArrivalNotification notification,
                                         boolean dispatch) {
        // Spring injects the schedule service in production. Direct-construction unit fixtures
        // without a timetable service retain their isolated behavior.
        if (transitScheduleService == null) return true;
        var snapshot = transitScheduleService.currentDeliverySnapshot(notification, delivery.getDeliveryDate());
        LocalDateTime now = nowUtc();
        if (snapshot.isEmpty()) {
            // Never dispatch an unverified legacy payload. Allow the next scheduler pass
            // to recover the snapshot while the original validity window still exists.
            LocalDateTime retry = now.plusSeconds(5);
            if (delivery.getHardDeadlineAt() != null && retry.isBefore(delivery.getHardDeadlineAt())) {
                delivery.markTransientFailure(retry, "TRANSIT_SNAPSHOT_MISSING", "시간표 재확인 대기");
            } else {
                delivery.markExpired("TRANSIT_SNAPSHOT_MISSING", "유효한 첫차·막차 시간표를 확인할 수 없습니다.");
            }
            deliveryRepository.save(delivery);
            return false;
        }
        // A recovery departure is a separately calculated, immutable origin departure;
        // do not substitute the already missed base departure.
        if (delivery.getDeliveryPhase() != DeliveryPhase.BASE) return true;
        var plan = snapshot.get();
        LocalDateTime departure = plan.getEffectiveDepartureAt().atZone(ZoneId.of(timeZone))
                .withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
        int offset = delivery.getReminderOffsetMinutes();
        int nextOffset = notification.getReminderOffsetMinutesList().stream()
                .filter(value -> value < offset).max(Integer::compareTo).orElse(0);
        LocalDateTime scheduled = departure.minusMinutes(offset);
        LocalDateTime deadline = departure.minusMinutes(nextOffset);
        if (!deadline.isAfter(now)) {
            delivery.markExpired("TRANSIT_TIMING_EXPIRED", "실시간 출발시각 변경으로 발송 유효 시간이 지났습니다.");
            deliveryRepository.save(delivery);
            return false;
        }
        boolean timingChanged = !scheduled.equals(delivery.getScheduledAt())
                || !deadline.equals(delivery.getHardDeadlineAt());
        if (timingChanged || (dispatch && delivery.getAttempts() > 1)) {
            int minutes = (int) Math.max(0, (Duration.between(now, departure).getSeconds() + 59) / 60);
            delivery.updateTransitTiming(notificationTitle(notification, minutes),
                    timingChanged ? notificationBody(notification, plan.getEstimatedDurationMinutes(), departure)
                            : delivery.getBody(), scheduled, deadline);
            deliveryRepository.save(delivery);
        }
        if (dispatch && scheduled.isAfter(now)) {
            LocalDateTime retry = delivery.getNextAttemptAt();
            delivery.markTransientFailure(retry != null && retry.isAfter(scheduled) ? retry : scheduled,
                    "TRANSIT_TIMING_CHANGED", "변경된 출발시각에 맞춰 발송을 대기합니다.");
            deliveryRepository.save(delivery);
            return false;
        }
        return true;
    }

    private record PushPayload(String deviceToken, String title, String body,
                               LocalDateTime hardDeadlineAt, String type,
                               boolean conditionalNightBus, String routeDetails) {
    }

    private void expireUnverifiedNightBus(Long deliveryId) {
        NotificationDelivery delivery = deliveryRepository.findByIdForUpdate(deliveryId).orElse(null);
        if (delivery == null || delivery.getStatus() != NotificationDeliveryStatus.SENDING) return;
        delivery.markExpired("NIGHT_BUS_LIVE_UNVERIFIED",
                "선택한 정류장에서 실제 운행 차량을 확인하지 못해 조건부 알림을 발송하지 않았습니다.");
        completeOneTimeIfNecessary(delivery);
        deliveryRepository.save(delivery);
        log.info("Conditional night bus push suppressed: deliveryId={}", deliveryId);
    }

    protected boolean claim(Long deliveryId) {
        NotificationDelivery delivery = deliveryRepository.findByIdForUpdate(deliveryId).orElse(null);
        if (delivery == null || delivery.getStatus() == NotificationDeliveryStatus.SENT
                || delivery.getStatus() == NotificationDeliveryStatus.FAILED
                || delivery.getStatus() == NotificationDeliveryStatus.EXPIRED) return false;
        if (org.hibernate.Hibernate.unproxy(delivery.getNotification()) instanceof ArrivalNotification arrival) {
            if (delivery.getScheduleRevision() != arrival.getScheduleRevision()) {
                delivery.markExpired("SCHEDULE_REVISED", "알림 설정이 수정되어 이전 예약을 발송하지 않습니다.");
                deliveryRepository.save(delivery);
                return false;
            }
            if (arrival.isTransitArchived()) {
                delivery.markExpired("TRANSIT_REPLACED", "첫차·막차 알림이 교체 또는 삭제되었습니다.");
                deliveryRepository.save(delivery);
                return false;
            }
            if (Boolean.FALSE.equals(arrival.getIsActive())) {
                delivery.markExpired("NOTIFICATION_INACTIVE", "비활성화된 알림은 발송하지 않습니다.");
                deliveryRepository.save(delivery);
                return false;
            }
        }
        LocalDateTime now = nowUtc();
        if (org.hibernate.Hibernate.unproxy(delivery.getNotification()) instanceof ArrivalNotification arrival
                && isTransit(arrival)) {
            // A currently in-flight send must never be reset by a second claimant.
            if (delivery.getStatus() == NotificationDeliveryStatus.SENDING
                    && delivery.getLastAttemptAt() != null
                    && delivery.getLastAttemptAt().isAfter(now.minus(SENDING_RETRY_DELAY))) return false;
            if (delivery.getStatus() == NotificationDeliveryStatus.PENDING
                    && delivery.getNextAttemptAt() != null && delivery.getNextAttemptAt().isAfter(now)) return false;
            if (!refreshTransitTiming(delivery, arrival, true)) return false;
        }
        if (delivery.getHardDeadlineAt() == null || !now.isBefore(delivery.getHardDeadlineAt())) {
            delivery.markExpired("DEADLINE", "알림 발송 유효 시간이 지났습니다.");
            completeOneTimeIfNecessary(delivery);
            deliveryRepository.save(delivery);
            return false;
        }
        if (delivery.getStatus() == NotificationDeliveryStatus.SENDING
                && delivery.getLastAttemptAt() != null
                && delivery.getLastAttemptAt().isAfter(now.minus(SENDING_RETRY_DELAY))) {
            return false;
        }
        if (delivery.getStatus() == NotificationDeliveryStatus.PENDING
                && delivery.getNextAttemptAt() != null
                && delivery.getNextAttemptAt().isAfter(now)) {
            return false;
        }
        delivery.markSending(now);
        deliveryRepository.save(delivery);
        return true;
    }

    protected void markSent(Long deliveryId) {
        // First/last acknowledgement and settings updates take the same owner lock first.
        // FCM itself is still called outside transactions; accepted messages cannot be withdrawn.
        arrivalNotificationRepository.lockTransitOwnerForDelivery(deliveryId);
        deliveryRepository.findByIdForUpdate(deliveryId).ifPresent(delivery -> {
            if (delivery.getStatus() != NotificationDeliveryStatus.SENDING
                    || delivery.getScheduleRevision() != delivery.getNotification().getScheduleRevision()) {
                // The FCM call succeeded but settings changed before acknowledgement was stored.
                // Preserve the expired status while recording the actual FCM acceptance.
                if (delivery.getStatus() == NotificationDeliveryStatus.SENDING) {
                    delivery.markExpired("SCHEDULE_REVISED", "알림 설정 변경으로 이전 발송을 종료합니다.");
                }
                delivery.recordAcceptedAt(nowUtc());
                deliveryRepository.save(delivery);
                return;
            }
            if (delivery.getStatus() == NotificationDeliveryStatus.SENDING) {
                LocalDateTime sentAt = nowUtc();
                if (delivery.getHardDeadlineAt() == null
                        || !sentAt.isBefore(delivery.getHardDeadlineAt())) {
                    delivery.markExpired("DEADLINE", "알림 발송 유효 시간이 지났습니다.");
                    completeOneTimeIfNecessary(delivery);
                    deliveryRepository.save(delivery);
                    return;
                }
                delivery.markSentAt(sentAt);
                if (isFinalReminder(delivery)) {
                    delivery.getNotification().updateLastSentDate(delivery.getDeliveryDate());
                    if (delivery.getNotification().getRepeatDays() == 0) {
                        delivery.getNotification().completeOneTimeNotification();
                    }
                }
                arrivalNotificationRepository.save((ArrivalNotification) org.hibernate.Hibernate.unproxy(delivery.getNotification()));
                deliveryRepository.save(delivery);
            }
        });
    }

    private LocalDateTime markFailure(Long deliveryId, Exception exception) {
        arrivalNotificationRepository.lockTransitOwnerForDelivery(deliveryId);
        NotificationDelivery delivery = deliveryRepository.findByIdForUpdate(deliveryId).orElse(null);
        if (delivery == null || delivery.getStatus() == NotificationDeliveryStatus.SENT
                || delivery.getStatus() == NotificationDeliveryStatus.FAILED
                || delivery.getStatus() == NotificationDeliveryStatus.EXPIRED) return null;
        if (delivery.getScheduleRevision() != delivery.getNotification().getScheduleRevision()) {
            delivery.markExpired("SCHEDULE_REVISED", "설정 변경 전 발송 실패로 새 일정을 종료하지 않습니다.");
            deliveryRepository.save(delivery);
            return null;
        }

        String code = exception instanceof FcmPushException fcm ? fcm.getErrorCode() : "DELIVERY_ERROR";
        String message = exception.getMessage();
        boolean permanent = exception instanceof FcmPushException fcm && fcm.isPermanent();
        if ("DELIVERY_EXPIRED".equals(code)) {
            delivery.markExpired("DEADLINE", message);
            completeOneTimeIfNecessary(delivery);
            deliveryRepository.save(delivery);
            return null;
        }
        if (permanent) {
            delivery.markFailed(code, message);
            if (isTokenPermanentFailure(code)) removeTokenIfStillCurrent(delivery);
            completeOneTimeIfNecessary(delivery);
            deliveryRepository.save(delivery);
            return null;
        }

        LocalDateTime now = nowUtc();
        if (org.hibernate.Hibernate.unproxy(delivery.getNotification()) instanceof ArrivalNotification arrival
                && isTransit(arrival) && !refreshTransitTiming(delivery, arrival, false)) return null;
        if (delivery.getHardDeadlineAt() == null || !now.isBefore(delivery.getHardDeadlineAt())) {
            delivery.markExpired("DEADLINE", "알림 발송 유효 시간이 지났습니다.");
            completeOneTimeIfNecessary(delivery);
            deliveryRepository.save(delivery);
            return null;
        }

        Duration delay = calculateRetryDelay(exception, delivery.getAttempts());
        LocalDateTime retryAt = now.plus(delay);
        if (!retryAt.isBefore(delivery.getHardDeadlineAt())) {
            delivery.markExpired("DEADLINE", "다음 재시도 전에 알림 발송 유효 시간이 지났습니다.");
            completeOneTimeIfNecessary(delivery);
            deliveryRepository.save(delivery);
            return null;
        }
        delivery.markTransientFailure(retryAt, code, message);
        deliveryRepository.save(delivery);
        return retryAt;
    }

    private boolean isTokenPermanentFailure(String errorCode) {
        return "UNREGISTERED".equals(errorCode) || "INVALID_ARGUMENT".equals(errorCode);
    }

    private Duration calculateRetryDelay(Exception exception, int attempts) {
        if (exception instanceof FcmPushException fcm && fcm.getRetryAfter() != null) {
            return fcm.getRetryAfter();
        }
        if (exception instanceof FcmPushException fcm && fcm.isQuotaExceeded()) {
            return retryProperties.getQuotaFallbackDelay();
        }

        int exponent = Math.max(0, Math.min(attempts - 1, 30));
        long multiplier = 1L << Math.min(exponent, 20);
        Duration uncapped = retryProperties.getExponentialBaseDelay().multipliedBy(multiplier);
        Duration capped = uncapped.compareTo(retryProperties.getMaxBackoff()) > 0
                ? retryProperties.getMaxBackoff() : uncapped;
        long jitterBound = (long) (capped.toMillis() * retryProperties.getJitterRatio());
        long jitter = jitterBound <= 0 ? 0 : ThreadLocalRandom.current().nextLong(jitterBound + 1);
        return capped.plusMillis(jitter);
    }

    private LocalDateTime deferForConcurrency(Long deliveryId) {
        NotificationDelivery delivery = deliveryRepository.findByIdForUpdate(deliveryId).orElse(null);
        if (delivery == null || delivery.getStatus() != NotificationDeliveryStatus.PENDING) return null;
        if (org.hibernate.Hibernate.unproxy(delivery.getNotification()) instanceof ArrivalNotification arrival
                && isTransit(arrival)) {
            if (delivery.getScheduleRevision() != arrival.getScheduleRevision()) {
                delivery.markExpired("SCHEDULE_REVISED", "알림 설정이 수정되었습니다.");
                deliveryRepository.save(delivery);
                return null;
            }
            if (!refreshTransitTiming(delivery, arrival, false)) return null;
        }
        LocalDateTime now = nowUtc();
        if (delivery.getHardDeadlineAt() == null || !now.isBefore(delivery.getHardDeadlineAt())) {
            delivery.markExpired("DEADLINE", "알림 발송 유효 시간이 지났습니다.");
            completeOneTimeIfNecessary(delivery);
            deliveryRepository.save(delivery);
            return null;
        }
        LocalDateTime retryAt = now.plus(retryProperties.getConcurrencyRetryDelay());
        if (!retryAt.isBefore(delivery.getHardDeadlineAt())) {
            delivery.markExpired("DEADLINE", "다음 재시도 전에 알림 발송 유효 시간이 지났습니다.");
            completeOneTimeIfNecessary(delivery);
            deliveryRepository.save(delivery);
            return null;
        }
        delivery.markTransientFailure(retryAt, "LOCAL_CONCURRENCY_LIMIT", "FCM 동시성 제한으로 재시도 대기 중입니다.");
        deliveryRepository.save(delivery);
        return retryAt;
    }

    private void expireOverdueDeliveries(LocalDateTime now) {
        List<NotificationDelivery> deliveries = deliveryRepository.findExpiredCandidates(
                now, PageRequest.of(0, BATCH_SIZE));
        for (NotificationDelivery delivery : deliveries) {
            new TransactionTemplate(transactionManager)
                    .executeWithoutResult(status -> expireDelivery(delivery.getId(), now));
        }
    }

    private void expireDelivery(Long deliveryId, LocalDateTime now) {
        NotificationDelivery delivery = deliveryRepository.findByIdForUpdate(deliveryId).orElse(null);
        if (delivery == null || (delivery.getStatus() != NotificationDeliveryStatus.PENDING
                && delivery.getStatus() != NotificationDeliveryStatus.SENDING)) return;
        // 만료 후보도 최신 시간표를 먼저 확인한다. 새 유효시간이 남아 있다면 유지한다.
        if (org.hibernate.Hibernate.unproxy(delivery.getNotification()) instanceof ArrivalNotification arrival
                && isTransit(arrival)) {
            if (delivery.getScheduleRevision() != arrival.getScheduleRevision()) {
                delivery.markExpired("SCHEDULE_REVISED", "알림 설정이 수정되었습니다.");
                deliveryRepository.save(delivery);
                return;
            }
            if (!refreshTransitTiming(delivery, arrival, false)) return;
        }
        if (delivery.getHardDeadlineAt() == null || !now.isBefore(delivery.getHardDeadlineAt())) {
            delivery.markExpired("DEADLINE", "알림 발송 유효 시간이 지났습니다.");
            completeOneTimeIfNecessary(delivery);
            deliveryRepository.save(delivery);
        }
    }

    private void scheduleRetry(Long deliveryId, LocalDateTime retryAt) {
        long delayMillis = Math.max(0,
                Duration.between(clock.instant(), retryAt.toInstant(ZoneOffset.UTC)).toMillis());
        retryTasks.compute(deliveryId, (id, current) -> {
            if (current != null && !current.isDone()) return current;
            return notificationRetryExecutor.schedule(() -> {
                retryTasks.remove(id);
                com.OnETA.common.ExternalApiCallCounter.runScheduler("알림 발송 재시도", () -> processDelivery(id));
            }, delayMillis, TimeUnit.MILLISECONDS);
        });
    }

    private void removeTokenIfStillCurrent(NotificationDelivery delivery) {
        Long userId = delivery.getNotification().getUser().getId();
        userDeviceTokenRepository.findByUserIdAndDeviceToken(userId, delivery.getDeviceToken())
                .ifPresent(userDeviceTokenRepository::delete);
    }

    private void completeOneTimeIfNecessary(NotificationDelivery delivery) {
        // 실패한 첫·막차 작업은 종료하되 알림 설정 자체는 성공 완료 처리하지 않는다.
        if (org.hibernate.Hibernate.unproxy(delivery.getNotification()) instanceof ArrivalNotification arrival
                && isTransit(arrival)) return;
        if (delivery.getNotification().getRepeatDays() == 0 && isFinalReminder(delivery)) {
            delivery.getNotification().completeOneTimeNotification();
            arrivalNotificationRepository.save((ArrivalNotification) org.hibernate.Hibernate.unproxy(delivery.getNotification()));
        }
    }

    private boolean isFinalReminder(NotificationDelivery delivery) {
        if (delivery.getDeliveryPhase() == DeliveryPhase.RECOVERY) return true;
        int finalOffset = delivery.getNotification().getReminderOffsetMinutesList().stream()
                .min(Integer::compareTo)
                .orElse(delivery.getNotification().getReminderOffsetMinutes());
        return delivery.getReminderOffsetMinutes() == finalOffset;
    }

    private LocalDateTime nowUtc() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
